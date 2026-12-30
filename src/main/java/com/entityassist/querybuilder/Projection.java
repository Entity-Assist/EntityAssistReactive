package com.entityassist.querybuilder;

import com.entityassist.querybuilder.builders.PredicateBuilder;
import jakarta.persistence.criteria.*;
import jakarta.persistence.metamodel.Metamodel;
import org.hibernate.query.criteria.*;
import org.hibernate.reactive.mutiny.Mutiny;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Stateless scalar projections with derived roots. A non-capturing definition is
 * compiled once per factory, event-loop thread, result type and immutable shape
 * while cached. Include every structural choice in the shape. Use named parameters
 * for request values and bind them on the fresh execution returned by select.
 * Capturing definitions are compiled for each invocation.
 */
public final class Projection<T> {
    private final HibernateCriteriaBuilder cb;
    private final JpaCriteriaQuery<T> query;
    private final Metamodel model;
    private final boolean managed;
    private int nextRestriction;
    private Map<String, Object> bindings;

    public Projection(HibernateCriteriaBuilder cb, JpaCriteriaQuery<T> query, Metamodel model) {
        this(cb, query, model, false);
    }

    private Projection(HibernateCriteriaBuilder cb, JpaCriteriaQuery<T> query, Metamodel model, boolean managed) {
        this.cb = cb;
        this.query = query;
        this.model = model;
        this.managed = managed;
    }

    public HibernateCriteriaBuilder cb() { return cb; }
    public JpaCriteriaQuery<T> query() { return query; }
    public Metamodel model() { return model; }

    // A restriction may carry request values. Never store them with a cached definition.
    String restrictionPrefix(Map<String, ?> values) {
        String prefix = "eaScoped" + nextRestriction++ + "_";
        if (!values.isEmpty()) {
            if (!managed) throw new IllegalStateException("Bound restrictions require Projection.select");
            if (bindings == null) bindings = new LinkedHashMap<>();
            values.forEach((name, value) -> bindings.put(prefix + name, value));
        }
        return prefix;
    }

    record Shape(Class<?> definition, Class<?> result, Object structure) implements SelectionPlans.Key {}

    public static <T, S> Mutiny.SelectionQuery<T> select(Mutiny.StatelessSession session, Class<T> result,
            S shape, BiConsumer<Projection<T>, S> definition) {
        var factory = session.getFactory();
        var type = definition.getClass();
        boolean reusable = type.isSynthetic() && type.getDeclaredFields().length == 0;
        class Definition implements Supplier<CriteriaQuery<?>> {
            private Projection<T> owner;

            public CriteriaQuery<?> get() {
                var cb = (HibernateCriteriaBuilder) factory.getCriteriaBuilder();
                owner = new Projection<>(cb, cb.createQuery(result), factory.getMetamodel(), true);
                definition.accept(owner, shape);
                return owner.query;
            }

            boolean parameterOnly() {
                return owner == null || owner.bindings == null;
            }
        }
        var compile = new Definition();
        var plan = reusable
                ? SelectionPlans.resolve(factory, new Shape(type, result, shape), compile, compile::parameterOnly)
                : compile.get();
        @SuppressWarnings("unchecked")
        var criteria = (CriteriaQuery<T>) plan;
        if (reusable && compile.parameterOnly()) return SelectionPlans.execute(session, criteria);
        var execution = session.createQuery(criteria);
        if (!compile.parameterOnly()) compile.owner.bindings.forEach(execution::setParameter);
        return execution;
    }

    /** Build a conjunction on a root or join, with explicit nested alternatives. */
    public PredicateBuilder where(Path<?> row) {
        return PredicateBuilder.on(cb, row);
    }

    /** Define an immutable lookup correlated to the supplied outer or nested scope. */
    public <E> ProjectionRows<E> rows(AbstractQuery<?> scope, Class<E> type) {
        return new ProjectionRows<>(cb, scope, type);
    }

    /** PostgreSQL statement time, evaluated anew on each execution. */
    public <V extends java.time.temporal.Temporal> JpaExpression<V> statementTime(Class<V> type) {
        return cb.function("statement_timestamp", type);
    }

    /** Interpret a PostgreSQL timestamp with offset stored as text. Invalid values fail the query. */
    public JpaExpression<Instant> instant(Expression<?> text) {
        return cb.sql("cast(? as timestamptz)", Instant.class, text);
    }

    /** Cast only matching rows. Other rows can contain arbitrary, non-temporal text. */
    public Expression<Instant> instantWhen(Predicate match, Expression<?> text) {
        return cb.<Instant>selectCase().when(match, instant(text)).otherwise(cb.nullLiteral(Instant.class));
    }

    /** Count non-null keys across all qualifying rows before pagination. */
    public JpaExpression<Long> countOver(Expression<?> key) {
        return cb.count(key, cb.createWindow());
    }

    /** FILTER on the window aggregate keeps non-matching rows in the result. */
    public JpaExpression<Long> countWhereOver(Expression<?> key, JpaPredicate condition) {
        return cb.count(key, condition, cb.createWindow());
    }

    /** Both false and SQL null indicate denial, including a missing left join. */
    public JpaPredicate denied(Expression<Boolean> permission) {
        return cb.not(cb.coalesce(permission, false));
    }

    /** PostgreSQL BOOL_AND ignores null inputs. Empty and all-null groups do not pass IS TRUE. */
    public JpaPredicate allTrue(Expression<Boolean> condition) {
        return cb.isTrue(cb.function("bool_and", Boolean.class, condition));
    }

    /** Require a distinct, non-null value for every counted row. Supply a non-null row key. */
    public JpaPredicate uniqueNonNull(Expression<?> row, Expression<?> value) {
        return cb.equal(cb.count(row), cb.countDistinct(value));
    }

    /** One named parameter per key. Include size in the shape and bind prefix0 through prefix(size-1). */
    public Expression<?>[] parameters(Class<?> type, String prefix, int size) {
        if (size < 1) throw new IllegalArgumentException("A key list requires at least one parameter");
        var keys = new Expression<?>[size];
        for (int i = 0; i < size; i++) keys[i] = cb.parameter(type, prefix + i);
        return keys;
    }

    /**
     * Register a named permission set once in this statement. The definition owns
     * the policy predicates and returns its key. Bind all request values as parameters.
     */
    public <K> PermissionCte<K> permissions(String name, Class<K> keyType,
            Function<JpaCriteriaQuery<jakarta.persistence.Tuple>, Expression<K>> definition) {
        var body = cb.createTupleQuery();
        var key = definition.apply(body);
        body.multiselect(key.alias("permissionKey"));
        return new PermissionCte<>(keyType, query.with(name, body));
    }

    /** Share a single permission set across categories while requiring a category on every lookup. */
    public <K, C> PermissionCte.Grouped<K, C> permissionsBy(String name, Class<K> keyType,
            Function<JpaCriteriaQuery<jakarta.persistence.Tuple>, PermissionCte.Entry<K, C>> definition) {
        var body = cb.createTupleQuery();
        var entry = definition.apply(body);
        body.multiselect(entry.key().alias("permissionKey"), entry.category().alias("category"));
        return new PermissionCte.Grouped<>(cb, keyType, query.with(name, body));
    }

    /** Build a derived table. Alias every projected column before referencing it outside. */
    public JpaDerivedRoot<jakarta.persistence.Tuple> from(JpaSelectCriteria<?> parent,
            java.util.function.Consumer<JpaSubQuery<jakarta.persistence.Tuple>> definition) {
        var inner = parent.subquery(jakarta.persistence.Tuple.class);
        definition.accept(inner);
        return parent.from(inner);
    }

    /** Start a fresh ordered list for a window or an ordinary query. */
    public ProjectionOrder order() {
        return new ProjectionOrder(this);
    }

    public JpaExpression<Long> rowNumber(Expression<?>[] partition, Order... order) {
        return cb.rowNumber(cb.createWindow().partitionBy(partition).orderBy(order));
    }

    public <V> JpaExpression<? extends V> maxWhere(Expression<V> value, JpaPredicate filter) {
        return cb.functionAggregate("max", value.getJavaType(), filter, value);
    }

    public JpaExpression<Long> countWhere(Expression<?> value, JpaPredicate filter) {
        return cb.count(value, filter);
    }
}

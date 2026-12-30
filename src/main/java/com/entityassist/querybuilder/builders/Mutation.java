package com.entityassist.querybuilder.builders;

import io.smallrye.mutiny.Uni;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import org.hibernate.query.criteria.*;
import org.hibernate.reactive.mutiny.Mutiny;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Mapped bulk statements on the caller's reactive session. Create a fresh builder for each
 * statement. No transaction, flush, persistence context refresh or retry is performed here.
 */
public final class Mutation {
    private final Mutiny.QueryProducer session;
    private final Mutiny.SessionFactory factory;
    private final HibernateCriteriaBuilder cb;

    private Mutation(Mutiny.QueryProducer session, Mutiny.SessionFactory factory) {
        this.session = session;
        this.factory = factory;
        this.cb = (HibernateCriteriaBuilder) factory.getCriteriaBuilder();
    }

    public static Mutation on(Mutiny.StatelessSession session) {
        return new Mutation(session, session.getFactory());
    }

    public static Mutation on(Mutiny.Session session) {
        return new Mutation(session, session.getFactory());
    }

    public HibernateCriteriaBuilder cb() {
        return cb;
    }

    private Class<?> mapped(String entity) {
        return factory.getMetamodel().entity(entity).getJavaType();
    }

    public interface Statement {
        Uni<Integer> execute();

        default Uni<Void> expect(int expected, Supplier<? extends RuntimeException> failure) {
            if (expected < 0) throw new IllegalArgumentException("Negative row count");
            return execute().invoke(count -> {
                if (count != expected) throw failure.get();
            }).replaceWithVoid();
        }

        default Uni<Void> requireRows(Supplier<? extends RuntimeException> failure) {
            return execute().invoke(count -> {
                if (count < 1) throw failure.get();
            }).replaceWithVoid();
        }
    }

    private Expression<?> expression(Object value) {
        Objects.requireNonNull(value, "Use a typed nullLiteral for SQL NULL");
        return value instanceof Expression<?> expr ? expr : cb.value(value);
    }

    public Statement insert(String entity, Map<String, ?> row) {
        return insertRows(entity, List.of(row));
    }

    /** Bind by the first row's column order. All rows must supply exactly the same columns. */
    public Statement insertRows(String entity, List<? extends Map<String, ?>> rows) {
        if (rows.isEmpty() || rows.getFirst().isEmpty()) throw new IllegalArgumentException("Empty insert");
        var insert = cb.createCriteriaInsertValues(mapped(entity));
        var first = rows.getFirst();
        var columns = new ArrayList<Path<?>>(first.size());
        for (var name : first.keySet()) {
            var path = WhereExpression.buildPath(insert.getTarget(), name);
            // Existing warehouse maps bind an association by its UUID without fetching the entity.
            if (first.get(name) instanceof UUID && !UUID.class.equals(path.getJavaType())) path = path.get("id");
            columns.add(path);
        }
        insert.setInsertionTargetPaths(columns);
        insert.values(rows.stream().map(row -> {
            if (!row.keySet().equals(first.keySet())) throw new IllegalArgumentException("Inconsistent insert columns");
            var values = new ArrayList<Expression<?>>(columns.size());
            for (var name : first.keySet()) values.add(expression(row.get(name)));
            return cb.values(values);
        }).toList());
        return () -> session.createMutationQuery(insert).executeUpdate();
    }

    public Update update(String entity) {
        return new Update(cb.createCriteriaUpdate(mapped(entity)));
    }

    public Delete delete(String entity) {
        return new Delete(cb.createCriteriaDelete(mapped(entity)));
    }

    /** Copy selected columns from rows of the same mapped entity. */
    public Copy copy(String entity) {
        return insertFrom(entity, entity);
    }

    /** Insert projected values into a different mapped entity. Filtering applies to the source. */
    public Copy insertFrom(String target, String source) {
        return new Copy(mapped(target), mapped(source), cb.createTupleQuery());
    }

    /** Insert one row when no target matches. Concurrent writers still need a lock or unique constraint. */
    public Statement insertIfAbsent(String entity, Map<String, ?> values, Consumer<PredicateBuilder> match) {
        if (values.isEmpty()) throw new IllegalArgumentException("Empty insert");
        var type = mapped(entity);
        var insert = cb.createCriteriaInsertSelect(type);
        var source = cb.createTupleQuery();
        var existing = source.subquery(Integer.class);
        var checks = PredicateBuilder.on(cb, existing.from(type));
        match.accept(checks);
        existing.select(cb.literal(1)).where(checks.build());
        var paths = new ArrayList<Path<?>>();
        var expressions = new ArrayList<jakarta.persistence.criteria.Selection<?>>();
        values.forEach((name, value) -> {
            var path = WhereExpression.buildPath(insert.getTarget(), name);
            if (value instanceof UUID && path.getJavaType() != UUID.class) path = path.get("id");
            paths.add(path);
            expressions.add(expression(value));
        });
        insert.setInsertionTargetPaths(paths);
        source.multiselect(expressions).where(cb.not(cb.exists(existing)));
        insert.select(source);
        return () -> session.createMutationQuery(insert).executeUpdate();
    }

    /** Filters accumulate. An empty operation fails before any SQL is submitted. */
    public abstract class Filtered<S extends Filtered<S>> implements Statement {
        private final PredicateBuilder checks;

        private Filtered(Path<?> row) {
            checks = PredicateBuilder.on(cb, row);
        }

        protected abstract S self();

        public S where(Consumer<PredicateBuilder> filter) {
            checks.allOf(filter);
            return self();
        }

        public S require(Predicate predicate) {
            checks.require(predicate);
            return self();
        }

        public S byId(Object id) {
            checks.eq("id", id);
            return self();
        }

        protected abstract Mutiny.MutationQuery prepare(Predicate restriction);

        @Override
        public final Uni<Integer> execute() {
            return prepare(checks.build()).executeUpdate();
        }
    }

    public final class Update extends Filtered<Update> {
        private final JpaCriteriaUpdate<?> query;
        private boolean assigned;

        private Update(JpaCriteriaUpdate<?> query) {
            super(query.getTarget());
            this.query = query;
        }

        protected Update self() { return this; }
        public JpaCriteriaUpdate<?> query() { return query; }

        public Update set(String attribute, Object value) {
            query.set(attribute, Objects.requireNonNull(value));
            assigned = true;
            return this;
        }

        /** Assign an SQL expression built against this update's criteria tree. */
        public <T> Update setExpression(String attribute, Expression<T> value) {
            Path<T> target = query.getTarget().get(attribute);
            query.set(target, Objects.requireNonNull(value));
            assigned = true;
            return this;
        }

        protected Mutiny.MutationQuery prepare(Predicate restriction) {
            if (!assigned) throw new IllegalStateException("Update without assignments");
            query.where(restriction);
            return session.createMutationQuery(query);
        }
    }

    public final class Delete extends Filtered<Delete> {
        private final JpaCriteriaDelete<?> query;

        private Delete(JpaCriteriaDelete<?> query) {
            super(query.getTarget());
            this.query = query;
        }

        protected Delete self() { return this; }
        public JpaCriteriaDelete<?> query() { return query; }

        protected Mutiny.MutationQuery prepare(Predicate restriction) {
            query.where(restriction);
            return session.createMutationQuery(query);
        }
    }

    public final class Copy extends Filtered<Copy> {
        private final JpaCriteriaInsertSelect<?> insert;
        private final JpaCriteriaQuery<jakarta.persistence.Tuple> source;
        private final JpaRoot<?> row;
        private final Map<String, Expression<?>> columns = new LinkedHashMap<>();

        private Copy(Class<?> target, Class<?> from, JpaCriteriaQuery<jakarta.persistence.Tuple> source) {
            this(target, source, source.from(from));
        }

        /** Add source joins, correlated predicates or set-returning functions to this INSERT SELECT. */
        public JpaCriteriaQuery<jakarta.persistence.Tuple> query() { return source; }

        private Copy(Class<?> type, JpaCriteriaQuery<jakarta.persistence.Tuple> source, JpaRoot<?> row) {
            super(row);
            this.source = source;
            this.row = row;
            insert = cb.createCriteriaInsertSelect(type);
        }

        protected Copy self() { return this; }

        public Copy value(String target, Object value) {
            if (columns.putIfAbsent(target, expression(value)) != null)
                throw new IllegalArgumentException("Duplicate target column " + target);
            return this;
        }

        public Copy from(String target, String attribute) {
            return value(target, WhereExpression.buildPath(row, attribute));
        }

        public Copy keep(String... attributes) {
            for (var name : attributes) from(name, name);
            return this;
        }

        protected Mutiny.MutationQuery prepare(Predicate restriction) {
            if (columns.isEmpty()) throw new IllegalStateException("Copy without columns");
            var paths = new ArrayList<Path<?>>(columns.size());
            for (var name : columns.keySet()) paths.add(WhereExpression.buildPath(insert.getTarget(), name));
            insert.setInsertionTargetPaths(paths);
            source.multiselect(new ArrayList<>(columns.values()));
            source.where(restriction);
            insert.select(source);
            return session.createMutationQuery(insert);
        }
    }
}

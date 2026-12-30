package com.entityassist.querybuilder.builders;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaPredicate;

import java.util.ArrayList;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * A group of conditions on a mapped row, join or derived root. Build inside a
 * projection definition only. A path is relative to that row. Expressions may
 * refer to other in-scope rows, parameters, aggregates or correlated queries.
 * Each group is mutable during definition and produces a snapshot on build.
 */
public final class PredicateBuilder {
    private final HibernateCriteriaBuilder cb;
    private final Path<?> row;
    private final boolean any;
    private final ArrayList<Predicate> conditions = new ArrayList<>();

    private PredicateBuilder(HibernateCriteriaBuilder cb, Path<?> row, boolean any) {
        this.cb = Objects.requireNonNull(cb);
        this.row = Objects.requireNonNull(row);
        this.any = any;
    }

    /** Start a conjunction. Use anyOf for alternatives within it. */
    public static PredicateBuilder on(HibernateCriteriaBuilder cb, Path<?> row) {
        return new PredicateBuilder(cb, row, false);
    }

    private Path<?> path(String attribute) {
        if (attribute.endsWith(".")) throw new IllegalArgumentException("Incomplete attribute path");
        return WhereExpression.buildPath(row, attribute);
    }

    /** Add a prebuilt condition such as a permission CTE or an EXISTS predicate. */
    public PredicateBuilder require(Predicate condition) {
        conditions.add(Objects.requireNonNull(condition));
        return this;
    }

    public PredicateBuilder allOf(Consumer<PredicateBuilder> group) {
        return group(false, group);
    }

    public PredicateBuilder anyOf(Consumer<PredicateBuilder> group) {
        return group(true, group);
    }

    private PredicateBuilder group(boolean alternatives, Consumer<PredicateBuilder> definition) {
        var nested = new PredicateBuilder(cb, row, alternatives);
        definition.accept(nested);
        return require(nested.build());
    }

    /** Compare a composite key using SQL equality for each matching attribute. */
    public PredicateBuilder sameAttributes(Path<?> other, String... attributes) {
        if (attributes.length == 0) throw new IllegalArgumentException("Missing key attributes");
        return allOf(keys -> {
            for (String attribute : attributes) keys.eq(attribute, WhereExpression.buildPath(other, attribute));
        });
    }

    /** Match both orientations of a pair without allowing mixed endpoints. */
    public PredicateBuilder eitherDirection(String source, String target, Object first, Object second) {
        return anyOf(pair -> pair
                .allOf(forward -> forward.eq(source, first).eq(target, second))
                .allOf(reverse -> reverse.eq(source, second).eq(target, first)));
    }

    /** Compare with a named parameter. Bind it on every execution. */
    public PredicateBuilder eqParameter(String attribute, Class<?> type, String parameter) {
        return eq(attribute, cb.parameter(type, parameter));
    }

    public PredicateBuilder eq(String attribute, Object value) {
        return eq(path(attribute), value);
    }

    public PredicateBuilder eq(Expression<?> left, Object right) {
        Objects.requireNonNull(right, "Use isNull for SQL null checks");
        return require(right instanceof Expression<?> expression ? cb.equal(left, expression) : cb.equal(left, right));
    }

    public PredicateBuilder ne(String attribute, Object value) {
        return ne(path(attribute), value);
    }

    public PredicateBuilder ne(Expression<?> left, Object right) {
        Objects.requireNonNull(right, "Use isNotNull for SQL null checks");
        return require(right instanceof Expression<?> expression ? cb.notEqual(left, expression) : cb.notEqual(left, right));
    }

    public PredicateBuilder isNull(String attribute) {
        return require(cb.isNull(path(attribute)));
    }

    public PredicateBuilder isNotNull(String attribute) {
        return require(cb.isNotNull(path(attribute)));
    }

    public PredicateBuilder isTrue(String attribute) {
        return require(cb.isTrue(this.<Boolean>typedPath(attribute)));
    }

    public PredicateBuilder like(String attribute, Expression<String> pattern) {
        return require(cb.like(this.<String>typedPath(attribute), pattern));
    }

    public PredicateBuilder in(String attribute, Object... values) {
        if (values.length == 0) throw new IllegalArgumentException("Empty membership list");
        return require(path(attribute).in(values));
    }

    public PredicateBuilder in(String attribute, Expression<?>... values) {
        if (values.length == 0) throw new IllegalArgumentException("Empty membership list");
        return require(path(attribute).in(values));
    }

    public <T extends Comparable<? super T>> PredicateBuilder lt(String attribute, T value) {
        return require(cb.lessThan(typedPath(attribute), Objects.requireNonNull(value)));
    }

    public <T extends Comparable<? super T>> PredicateBuilder lt(String attribute, Expression<T> right) {
        return lt(this.<T>typedPath(attribute), right);
    }

    public <T extends Comparable<? super T>> PredicateBuilder lt(Expression<T> left, Expression<? extends T> right) {
        return require(cb.lessThan(left, right));
    }

    public <T extends Comparable<? super T>> PredicateBuilder le(String attribute, T value) {
        return require(cb.lessThanOrEqualTo(typedPath(attribute), Objects.requireNonNull(value)));
    }

    public <T extends Comparable<? super T>> PredicateBuilder le(String attribute, Expression<T> right) {
        return le(this.<T>typedPath(attribute), right);
    }

    public <T extends Comparable<? super T>> PredicateBuilder le(Expression<T> left, Expression<? extends T> right) {
        return require(cb.lessThanOrEqualTo(left, right));
    }

    public <T extends Comparable<? super T>> PredicateBuilder gt(String attribute, T value) {
        return require(cb.greaterThan(typedPath(attribute), Objects.requireNonNull(value)));
    }

    public <T extends Comparable<? super T>> PredicateBuilder gt(String attribute, Expression<T> right) {
        return gt(this.<T>typedPath(attribute), right);
    }

    public <T extends Comparable<? super T>> PredicateBuilder gt(Expression<T> left, Expression<? extends T> right) {
        return require(cb.greaterThan(left, right));
    }

    public <T extends Comparable<? super T>> PredicateBuilder ge(String attribute, T value) {
        return require(cb.greaterThanOrEqualTo(typedPath(attribute), Objects.requireNonNull(value)));
    }

    public <T extends Comparable<? super T>> PredicateBuilder ge(String attribute, Expression<T> right) {
        return ge(this.<T>typedPath(attribute), right);
    }

    public <T extends Comparable<? super T>> PredicateBuilder ge(Expression<T> left, Expression<? extends T> right) {
        return require(cb.greaterThanOrEqualTo(left, right));
    }

    @SuppressWarnings("unchecked")
    private <T> Path<T> typedPath(String attribute) {
        return (Path<T>) path(attribute);
    }

    /** Empty groups are rejected so accidentally missing access rules cannot match all rows. */
    public JpaPredicate build() {
        if (conditions.isEmpty()) throw new IllegalStateException("Empty predicate group");
        if (conditions.size() == 1 && conditions.getFirst() instanceof JpaPredicate single) return single;
        var terms = java.util.List.copyOf(conditions);
        return any ? cb.or(terms) : cb.and(terms);
    }
}

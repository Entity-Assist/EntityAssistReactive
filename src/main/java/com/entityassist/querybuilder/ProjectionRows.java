package com.entityassist.querybuilder;

import com.entityassist.querybuilder.builders.PredicateBuilder;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaSubQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * A correlated lookup defined inside a projection. Each terminal builds a fresh
 * subquery in the parent scope. Predicates accumulate without replacing earlier
 * restrictions, so a base lookup can be reused for both count and existence.
 */
public final class ProjectionRows<E> {
    private final HibernateCriteriaBuilder cb;
    private final AbstractQuery<?> parent;
    private final Class<E> type;
    private final BiFunction<AbstractQuery<?>, Root<E>, Predicate> filter;

    /** Also usable inside a QueryBuilder selection without creating a separate Projection. */
    public ProjectionRows(HibernateCriteriaBuilder cb, AbstractQuery<?> parent, Class<E> type) {
        this(cb, parent, type, null);
    }

    private ProjectionRows(HibernateCriteriaBuilder cb, AbstractQuery<?> parent, Class<E> type,
            BiFunction<AbstractQuery<?>, Root<E>, Predicate> filter) {
        this.cb = cb;
        this.parent = parent;
        this.type = type;
        this.filter = filter;
    }

    /** Build fluent restrictions on this lookup without changing the base lookup. */
    public ProjectionRows<E> matching(java.util.function.Consumer<PredicateBuilder> definition) {
        return where(row -> {
            var predicates = PredicateBuilder.on(cb, row);
            definition.accept(predicates);
            return predicates.build();
        });
    }

    public ProjectionRows<E> where(Function<Root<E>, Predicate> predicate) {
        return where((scope, row) -> predicate.apply(row));
    }

    /** Use this form when the predicate itself needs a nested lookup. */
    public ProjectionRows<E> where(BiFunction<AbstractQuery<?>, Root<E>, Predicate> predicate) {
        java.util.Objects.requireNonNull(predicate);
        return new ProjectionRows<>(cb, parent, type, filter == null ? predicate
                : (scope, row) -> cb.and(filter.apply(scope, row), predicate.apply(scope, row)));
    }

    private Root<E> from(Subquery<?> query) {
        var row = query.from(type);
        if (filter != null) query.where(filter.apply(query, row));
        return row;
    }

    /** Apply to a fresh row lookup. SCALAR limits a non-null projection to one match. */
    public enum Probe {
        EXISTS, SCALAR;

        public Predicate test(CriteriaBuilder cb, JpaSubQuery<Integer> lookup) {
            lookup.select(cb.literal(1));
            return this == EXISTS ? cb.exists(lookup) : cb.isNotNull(lookup.fetch(1));
        }
    }

    public Predicate exists() {
        return exists(Probe.EXISTS);
    }

    public Predicate exists(Probe probe) {
        var query = (JpaSubQuery<Integer>) parent.subquery(Integer.class);
        from(query);
        return probe.test(cb, query);
    }

    /** Check base multiplicity before eligibility. A rejected extra row must still count. */
    public Predicate exactlyOneMatching(String nonNullKey, BiFunction<AbstractQuery<?>, Root<E>, Predicate> eligible) {
        return cb.and(cb.equal(count(nonNullKey), 1L), where(eligible).exists());
    }

    public Predicate notExists() {
        return cb.not(exists());
    }

    /** Count matching rows, including duplicate matches introduced by other roots. */
    public Predicate exactlyOne() {
        var query = parent.subquery(Long.class);
        var row = from(query);
        query.select(cb.count(row));
        return cb.equal(query, cb.literal(1L));
    }

    /** Exact count of non-null attribute values, including duplicates. */
    public Subquery<Long> count(String attribute) {
        var query = parent.subquery(Long.class);
        var row = from(query);
        return query.select(cb.count(row.get(attribute)));
    }
}

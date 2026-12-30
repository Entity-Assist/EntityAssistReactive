package com.entityassist.querybuilder.builders;

import com.entityassist.querybuilder.QueryBuilder;
import io.smallrye.mutiny.Uni;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import org.hibernate.reactive.mutiny.Mutiny;

import java.lang.ref.WeakReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Two filter-only probes with one snapshot and statement clock. The required set must have
 * exactly one row. Only then can the independent exclusion set reject the match.
 *
 * <p>The definition must contain only fixed predicates and named parameters. Bind all request
 * values on each execution. Never capture a session, tenant or user in the definition.
 * Only the criteria tree is reused, never results, bindings or executable queries.
 *
 * @param <B> a session-bound builder with no per-execution select hooks
 */
public final class Check<B extends QueryBuilder<?, ?, ?>> {
    /** The required count takes precedence over an exclusion. */
    public enum Result {
        /** The required filter matched zero or multiple rows. */
        NOT_UNIQUE,
        /** The exclusion filter matched at least one row. */
        EXCLUDED,
        /** Exactly one required match and no exclusions. */
        MATCH
    }

    private final Function<Mutiny.QueryProducer, B> factory;
    private final Consumer<B> required;
    private final Consumer<B> excluded;
    // Keep a single weak entry per thread. Criteria trees are not shared between event loops.
    private final ThreadLocal<WeakReference<Plan>> plans = new ThreadLocal<>();
    private record Plan(CriteriaBuilder owner, boolean stateless, CriteriaQuery<Boolean> criteria) {}

    private Check(Function<Mutiny.QueryProducer, B> factory, Consumer<B> required, Consumer<B> excluded) {
        this.factory = factory;
        this.required = required;
        this.excluded = excluded;
    }

    /** Define a fixed pair of predicates. Supply a new session-bound builder for each branch. */
    public static <B extends QueryBuilder<?, ?, ?>> Check<B> exactlyOneAndNone(
            Function<Mutiny.QueryProducer, B> factory, Consumer<B> required, Consumer<B> excluded) {
        return new Check<>(factory, required, excluded);
    }

    /** Create a fresh execution and bind every request parameter before the database call. */
    public Uni<Result> execute(Mutiny.StatelessSession session, Consumer<Mutiny.SelectionQuery<Boolean>> bind) {
        return execute(session, session.getFactory().getCriteriaBuilder(), true, bind);
    }

    /** Execute the same check with a caller-owned stateful session. */
    public Uni<Result> execute(Mutiny.Session session, Consumer<Mutiny.SelectionQuery<Boolean>> bind) {
        return execute(session, session.getFactory().getCriteriaBuilder(), false, bind);
    }

    private Uni<Result> execute(Mutiny.QueryProducer session, CriteriaBuilder cb, boolean stateless,
                                Consumer<Mutiny.SelectionQuery<Boolean>> bind) {
        var ref = plans.get();
        var plan = ref == null ? null : ref.get();
        if (plan == null || plan.owner() != cb || plan.stateless() != stateless) {
            plan = new Plan(cb, stateless, build(session, cb));
            plans.set(new WeakReference<>(plan));
        }
        var operation = session.createQuery(plan.criteria());
        bind.accept(operation);
        // Zero or multiple matches fail closed. A second row proves duplication without a full count.
        return operation.setMaxResults(2).getResultList().map(rows -> {
            if (rows.size() != 1) return Result.NOT_UNIQUE;
            return rows.getFirst() ? Result.EXCLUDED : Result.MATCH;
        });
    }

    private static boolean boundTo(QueryBuilder<?, ?, ?> builder, Mutiny.QueryProducer session) {
        return builder.isStateless() ? builder.getEntityManagerStateless() == session
                : builder.getEntityManager() == session;
    }

    private CriteriaQuery<Boolean> build(Mutiny.QueryProducer session, CriteriaBuilder cb) {
        var query = cb.createQuery(Boolean.class);
        var first = factory.apply(session);
        var second = factory.apply(session);
        if (first == second || !boundTo(first, session) || !boundTo(second, session)) {
            throw new IllegalArgumentException("Expected fresh builders on the supplied session");
        }

        var any = query.subquery(Integer.class);
        first.setRoot(query.from(first.getEntityClass()));
        second.setRoot(any.from(second.getEntityClass()));
        required.accept(first);
        excluded.accept(second);
        query.where(filters(first));
        any.select(cb.literal(1)).where(filters(second));
        return query.select(cb.exists(any));
    }

    private static Predicate[] filters(QueryBuilder<?, ?, ?> builder) {
        if (!builder.onSelect() || !builder.getJoins().isEmpty() || !builder.getGroupBys().isEmpty()
                || !builder.getHavingExpressions().isEmpty() || !builder.getOrderBys().isEmpty()
                || !builder.getCtes().isEmpty() || !builder.getSelections().isEmpty()) {
            throw new IllegalArgumentException("Expected a filter-only builder");
        }
        return builder.getFilters().toArray(Predicate[]::new);
    }
}

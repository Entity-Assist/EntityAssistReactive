package com.entityassist.querybuilder;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Order;
import org.hibernate.query.criteria.JpaExpression;

import java.util.ArrayList;
import java.util.List;

/**
 * Ordered expressions for a projection or a ROW_NUMBER window. Build in the
 * projection definition. Each terminal takes a snapshot of the terms so later
 * additions cannot change a previously built order.
 */
public final class ProjectionOrder {
    private final Projection<?> projection;
    private final List<Order> terms = new ArrayList<>();

    ProjectionOrder(Projection<?> projection) {
        this.projection = projection;
    }

    public ProjectionOrder asc(Expression<?> key) {
        terms.add(projection.cb().asc(key));
        return this;
    }

    public ProjectionOrder desc(Expression<?> key) {
        terms.add(projection.cb().desc(key));
        return this;
    }

    /** Append a descending timestamp and descending tie-breaker, preserving dialect null ordering. */
    public ProjectionOrder latestFirst(Expression<?> timestamp, Expression<?> tieBreaker) {
        return desc(timestamp).desc(tieBreaker);
    }

    /** Use with query.orderBy(...) in the same query scope. */
    public List<Order> orders() {
        if (terms.isEmpty()) throw new IllegalStateException("At least one order expression is required");
        return List.copyOf(terms);
    }

    /** Rank each partition independently. With zero partition keys the entire result is ranked. */
    public JpaExpression<Long> rowNumberBy(Expression<?>... partition) {
        return projection.rowNumber(partition.clone(), orders().toArray(Order[]::new));
    }
}

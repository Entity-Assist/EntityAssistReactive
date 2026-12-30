package com.entityassist.querybuilder;

import com.entityassist.enumerations.OrderByType;
import com.entityassist.enumerations.SelectAggregrate;
import jakarta.persistence.criteria.*;
import jakarta.persistence.metamodel.SingularAttribute;

import java.util.*;

/** Structural key for the parts of a selection that do not contain request values. */
record SelectionLayout(List<Link> joins, List<Node> columns, List<Node> groups, List<Sort> orders) {
    private record Link(int parent, String attribute, JoinType type) {}
    private record Sort(Node expression, boolean ascending, Nulls nulls) {}
    private sealed interface Node permits Source, Field, Call {}
    private record Source(int index) implements Node {}
    private record Field(Node parent, String attribute, String alias) implements Node {}
    private record Call(SelectAggregrate operation, String name, Class<?> type,
                        List<Node> arguments, String alias) implements Node {}

    // Request-local metadata. Only the detached nodes above go into the cache.
    record Operation(SelectAggregrate operation, String name, Class<?> type, List<Expression<?>> arguments) {}

    static SelectionLayout capture(QueryBuilder<?, ?, ?> builder, Collection<Selection<?>> selections,
                                   List<Order> orders, Map<Expression<?>, Operation> operations) {
        var reader = new Reader(operations);
        if (!reader.visit(builder.getRoot())) return null;
        for (var join : builder.getJoins()) {
            if (join.getExecutor() != null || join.getOnBuilder() != null
                    || !reader.sources.containsKey(join.getGeneratedRoot())) return null;
        }
        var columns = reader.read(selections);
        var groups = reader.read(builder.getGroupBys());
        if (columns == null || groups == null) return null;
        var sorts = new ArrayList<Sort>();
        for (var entry : builder.getOrderBys().entrySet()) {
            if (!(entry.getKey() instanceof SingularAttribute<?, ?> attribute)) return null;
            sorts.add(new Sort(new Field(new Source(0), attribute.getName(), null),
                    entry.getValue() != OrderByType.DESC, Nulls.NONE));
        }
        for (var order : orders) {
            Node node = reader.node(order.getExpression());
            if (node == null) return null;
            sorts.add(new Sort(node, order.isAscending(), order.getNullPrecedence()));
        }
        return new SelectionLayout(List.copyOf(reader.links), columns, groups, List.copyOf(sorts));
    }

    private static final class Reader {
        final List<Link> links = new ArrayList<>();
        final Map<From<?, ?>, Source> sources = new IdentityHashMap<>();
        final Map<Expression<?>, Operation> operations;

        Reader(Map<Expression<?>, Operation> operations) {
            this.operations = operations;
        }

        boolean visit(From<?, ?> from) {
            if (!from.getFetches().isEmpty() || from.getAlias() != null) return false;
            var source = new Source(sources.size());
            sources.put(from, source);
            for (var join : from.getJoins()) {
                if (join instanceof org.hibernate.query.criteria.JpaTreatedJoin<?, ?, ?>
                        || join.getOn() != null || join.getAttribute() == null || join.getParent() != from) return false;
                links.add(new Link(source.index(), join.getAttribute().getName(), join.getJoinType()));
                if (!visit(join)) return false;
            }
            return true;
        }

        List<Node> read(Collection<? extends Selection<?>> items) {
            var nodes = new ArrayList<Node>(items.size());
            for (var item : items) {
                var node = node(item);
                if (node == null) return null;
                nodes.add(node);
            }
            return List.copyOf(nodes);
        }

        Node node(Selection<?> selection) {
            if (selection instanceof From<?, ?> from) return sources.get(from);
            if (selection instanceof Path<?> path && path.getParentPath() != null
                    && path.getModel() instanceof SingularAttribute<?, ?> attribute) {
                var parent = node(path.getParentPath());
                return parent == null ? null : new Field(parent, attribute.getName(), path.getAlias());
            }
            var op = operations == null ? null : operations.get(selection);
            if (op == null) return null;
            var args = read(op.arguments());
            return args == null ? null : new Call(op.operation(), op.name(), op.type(), args, selection.getAlias());
        }
    }

    void apply(CriteriaBuilder cb, CriteriaQuery<Object> query, Root<?> root) {
        var sources = new ArrayList<From<?, ?>>();
        sources.add(root);
        for (var link : joins) sources.add(sources.get(link.parent()).join(link.attribute(), link.type()));
        var writer = new Writer(cb, sources);
        if (columns.isEmpty()) query.select(root);
        else if (columns.size() == 1) query.select(writer.expression(columns.getFirst()));
        else query.multiselect(columns.stream().map(writer::expression).toArray(Selection[]::new));
        if (!groups.isEmpty()) query.groupBy(groups.stream().map(writer::expression).toArray(Expression[]::new));
        if (!orders.isEmpty()) query.orderBy(orders.stream().map(sort -> sort.ascending()
                ? cb.asc(writer.expression(sort.expression()), sort.nulls())
                : cb.desc(writer.expression(sort.expression()), sort.nulls())).toList());
    }

    private record Writer(CriteriaBuilder cb, List<From<?, ?>> sources) {
        @SuppressWarnings({"unchecked", "rawtypes"})
        Expression<?> expression(Node node) {
            if (node instanceof Source source) return sources.get(source.index());
            if (node instanceof Field field) {
                var path = ((Path<?>) expression(field.parent())).get(field.attribute());
                if (field.alias() != null) path.alias(field.alias());
                return path;
            }
            var call = (Call) node;
            Expression[] args = call.arguments().stream().map(this::expression).toArray(Expression[]::new);
            Expression<?> result = switch (call.operation()) {
                case None -> cb.function(call.name(), call.type(), args);
                case Avg -> cb.avg(args[0]);
                case Count -> cb.count(args[0]);
                case CountDistinct -> cb.countDistinct(args[0]);
                case Max -> cb.max(args[0]);
                case Min -> cb.min(args[0]);
                case Sum -> cb.sum(args[0]);
                case SumDouble -> cb.sumAsDouble(args[0]);
                case SumLong -> cb.sumAsLong(args[0]);
            };
            if (call.alias() != null) result.alias(call.alias());
            return result;
        }
    }
}

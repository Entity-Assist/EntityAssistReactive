package com.entityassist.querybuilder;

import com.entityassist.BaseEntity;
import com.entityassist.enumerations.OrderByType;
import com.entityassist.enumerations.Operand;
import com.entityassist.enumerations.SelectAggregrate;
import com.entityassist.querybuilder.builders.CteExpression;
import com.entityassist.querybuilder.builders.DefaultQueryBuilder;
import com.entityassist.querybuilder.builders.JoinExpression;
import com.entityassist.services.querybuilders.IQueryBuilder;
import com.google.common.base.Strings;
import io.smallrye.mutiny.Uni;
import jakarta.persistence.CacheRetrieveMode;
import jakarta.persistence.CacheStoreMode;
import jakarta.persistence.NoResultException;
import jakarta.persistence.criteria.*;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.validation.constraints.NotNull;
import lombok.extern.log4j.Log4j2;
import jakarta.persistence.QueryFlushMode;
import org.hibernate.NonUniqueResultException;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaCriteriaQuery;
import org.hibernate.query.criteria.JpaCteCriteria;
import org.hibernate.query.criteria.JpaRoot;
import org.hibernate.query.criteria.JpaSubQuery;
import org.hibernate.reactive.mutiny.Mutiny;

import java.io.Serializable;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.IdentityHashMap;
import java.util.function.Function;

import static com.entityassist.querybuilder.builders.IFilterExpression.isPluralOrMapAttribute;
import static com.entityassist.querybuilder.builders.IFilterExpression.isSingularAttribute;

/**
 * Concrete high-level query execution builder used by user-defined builder subclasses.
 * Extends the fluent DSL with result execution methods such as {@code get()}, {@code getAll()},
 * {@code getCount()}, {@code delete()}, and {@code truncate()}.
 *
 * @param <J> The concrete builder type (CRTP self-reference)
 * @param <E> The entity type
 * @param <I> The entity ID type
 */
@Log4j2
@SuppressWarnings({"unchecked", "unused"})
public abstract class QueryBuilder<
                J extends QueryBuilder<J, E, I>, E extends BaseEntity<E, J, I>, I extends Serializable>
        extends DefaultQueryBuilder<J, E, I> implements IQueryBuilder<J, E, I> {
    /**
     * Marks if this query is selected
     */
    private boolean selected;
    /**
     * If the first result must be returned from a list
     */
    private boolean returnFirst;


    private record Comparison(String path, Operand operator, Class<?> type, boolean clock) {}
    private record Input(Comparison shape, Object value) {}
    private record Restriction(Enum<?> shape, Map<String, ?> values, PlanPredicate predicate) {}

    @FunctionalInterface
    protected interface PlanPredicate {
        Predicate build(JpaCriteriaQuery<?> query, From<?, ?> root, String prefix);
    }

    private List<Restriction> restrictions;
    private Predicate restrictionGuard;
    private IdentityHashMap<Predicate, Input> comparisons;
    private Expression<?> clock;
    private boolean reuse = true;
    private boolean reused;

    /** Whether the most recent getAll call found an existing criteria definition. */
    public boolean wasPlanReused() {
        return reused;
    }

    private static final ClassValue<Boolean> STANDARD_SELECTION = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("getQuery").getDeclaringClass() == QueryBuilder.class
                        && type.getMethod("onSelect").getDeclaringClass() == QueryBuilder.class;
            } catch (NoSuchMethodException ignored) {
                return false;
            }
        }
    };

    @Override
    public final J inProjection(Projection<?> owner, AbstractQuery<?> scope) {
        requireFreshBuilder();
        requireScope(owner, scope);
        attachProjection(owner, scope.from(getEntityClass()));
        return (J) this;
    }

    @Override
    public final J onRow(Projection<?> owner, From<?, ?> row) {
        requireFreshBuilder();
        if (row.getJavaType() != getEntityClass()) throw new IllegalArgumentException("Wrong mapped row type");
        attachProjection(owner, row);
        return (J) this;
    }

    private boolean composed;

    private void requireFreshBuilder() {
        requireFilterOnly();
        if (isProjectionScoped() || !getFilters().isEmpty() || restrictions != null || !getJoins().isEmpty()
                || !getWhereExpressions().isEmpty() || (getRoot() != null && !getRoot().getJoins().isEmpty())) {
            throw new IllegalStateException("Attach the builder before configuring any predicates");
        }
    }

    private void requireFilterOnly() {
        if (selected || isDelete() || isUpdate() || !getSelections().isEmpty() || !getGroupBys().isEmpty()
                || !getHavingExpressions().isEmpty() || !getOrderBys().isEmpty() || !getOrderByExpressions().isEmpty()
                || getFirstResults() != null || getMaxResults() != null || getConstruct() != null) {
            throw new IllegalStateException("Only an unexecuted filter builder can contribute a predicate");
        }
    }

    /** Resolve hooks, joins and mandatory permissions on the owner's criteria, without executing a select. */
    @Override
    public final Predicate asPredicate() {
        var owner = projectionOwner();
        if (composed) throw new IllegalStateException("Predicate already composed");
        composed = true;
        requireFilterOnly();
        if (!onSelect()) throw new IllegalStateException("Predicate rejected by onSelect()");
        requireFilterOnly();
        if (projectionOwner() != owner) throw new IllegalStateException("Predicate owner changed");
        var terms = new ArrayList<Predicate>();
        for (var join : getJoins()) {
            var row = join.getGeneratedRoot();
            if (row == null) throw new IllegalStateException("Expected an attached join");
            if (join.getOnBuilder() != null) {
                var on = join.getOnBuilder().composeJoin(owner, row);
                row.on(row.getOn() == null ? on : owner.cb().and(row.getOn(), on));
            }
            if (join.getExecutor() != null) terms.add(join.getExecutor().composeJoin(owner, row));
        }
        for (var filter : getFilters()) if (filter != restrictionGuard) terms.add(filter);
        if (restrictions != null) {
            for (var restriction : restrictions) {
                String prefix = owner.restrictionPrefix(restriction.values());
                terms.add(restriction.predicate().build(owner.query(), getRoot(), prefix));
            }
        }
        if (terms.isEmpty()) throw new IllegalStateException("No row filters");
        return terms.size() == 1 ? terms.getFirst() : owner.cb().and(terms);
    }

    private Predicate composeJoin(Projection<?> owner, From<?, ?> row) {
        // Never replay opaque conditions onto a different root. Bind the join before adding them.
        if (!isProjectionScoped()) onRow(owner, row);
        if (projectionOwner() != owner || getRoot() != row) throw new IllegalArgumentException("Foreign join");
        return asPredicate();
    }

    /** Disable automatic list plan reuse for diagnostics. */
    public J withoutPlanReuse() {
        reuse = false;
        return (J) this;
    }

    /** Add a mandatory AND restriction. Each enum constant must describe a fixed predicate
     * using only the supplied root, factory metadata and prefixed named parameters. */
    protected final J restrictSelection(Enum<?> shape, Map<String, ?> values, PlanPredicate predicate) {
        if (selected || isDelete() || isUpdate()) throw new IllegalStateException("Expected an open select");
        if (restrictions == null) {
            restrictions = new ArrayList<>();
            // A raw filter copy cannot carry a statement-level CTE or its bindings.
            // Deny matches unless this builder materializes the complete restriction.
            restrictionGuard = getCriteriaBuilder().disjunction();
            getFilters().add(restrictionGuard);
        }
        restrictions.add(new Restriction(shape, Map.copyOf(values), predicate));
        return (J) this;
    }

    @Override
    public <T extends java.time.temporal.Temporal> Expression<T> statementTime(Class<T> type) {
        var expression = getCriteriaBuilder().function("statement_timestamp", type);
        clock = expression;
        return expression;
    }

    @Override
    protected final void trackComparison(Predicate predicate, String path, Operand op, Object value) {
        if (value == null) return;
        boolean time = value == clock;
        if (time ? op != Operand.LessThanEqualTo && op != Operand.GreaterThan
                : op != Operand.Equals || !(value instanceof UUID || value instanceof String
                        || value instanceof Long || value instanceof Integer || value instanceof Boolean)) return;
        if (comparisons == null) comparisons = new IdentityHashMap<>();
        Class<?> type = time ? clock.getJavaType() : value.getClass();
        comparisons.put(predicate, new Input(new Comparison(path, op, type, time), time ? null : value));
    }

    @Override
    public void reset(From newRoot) {
        if (restrictions != null) {
            throw new IllegalStateException("Cannot transfer a statement restriction to another root");
        }
        super.reset(newRoot);
        comparisons = null;
        operations = null;
    }

    private void addRestrictions(JpaCriteriaQuery<?> query, From<?, ?> root, List<Predicate> predicates) {
        if (restrictions == null) return;
        for (int i = 0; i < restrictions.size(); i++) {
            predicates.add(restrictions.get(i).predicate().build(query, root, "eaFilter" + i + "_"));
        }
    }

    private <T> Mutiny.SelectionQuery<T> bindRestrictions(Mutiny.SelectionQuery<T> query) {
        if (restrictions != null) {
            for (int i = 0; i < restrictions.size(); i++) {
                String prefix = "eaFilter" + i + "_";
                restrictions.get(i).values().forEach((name, value) -> query.setParameter(prefix + name, value));
            }
        }
        return query;
    }

    private IdentityHashMap<Expression<?>, SelectionLayout.Operation> operations;

    /** Build a database function while retaining its arguments for automatic criteria reuse. */
    @Override
    public <T> Expression<T> function(String name, Class<T> type, Expression<?>... arguments) {
        var result = getCriteriaBuilder().function(name, type, arguments);
        remember(result, new SelectionLayout.Operation(SelectAggregrate.None, name, type, List.of(arguments)));
        return result;
    }

    @Override
    protected final void addAggregate(SelectAggregrate operation, Expression<?> argument, Expression<?> result) {
        super.addAggregate(operation, argument, result);
        remember(result, new SelectionLayout.Operation(operation, null, result.getJavaType(), List.of(argument)));
    }

    private void remember(Expression<?> result, SelectionLayout.Operation operation) {
        if (operations == null) operations = new IdentityHashMap<>();
        operations.put(result, operation);
    }

    // Only replay structures fully represented by the key. Unknown predicates, OR groups,
    // and opaque expressions always use the original criteria and execution hooks.
    private <T> Mutiny.SelectionQuery<T> plannedList(Class<T> result) {
        reused = false;
        if (isProjectionScoped() || !reuse || selected || !isStateless() || isDelete() || isUpdate()
                || !STANDARD_SELECTION.get(getClass())
                || !getCtes().isEmpty() || !getHavingExpressions().isEmpty() || getConstruct() != null) return null;
        var query = (JpaCriteriaQuery<?>) getCriteriaQuery();
        From<?, ?> root = getRoot();
        if (query.getResultType() != Object.class || query.getRoots().size() != 1 || !query.getRoots().contains(root)
                || root.getJavaType() != getEntityClass() || !root.getFetches().isEmpty()
                || query.getSelection() != null || query.getRestriction() != null || !query.getGroupList().isEmpty()
                || query.getGroupRestriction() != null || query.getOffset() != null || query.getFetch() != null
                || !query.getCteCriterias().isEmpty()) return null;
        String column = null;
        SelectionLayout layout = null;
        if (getJoins().isEmpty() && root.getJoins().isEmpty() && getGroupBys().isEmpty()
                && getOrderBys().isEmpty() && query.getOrderList().isEmpty() && getSelections().size() <= 1
                && operations == null) {
            if (!getSelections().isEmpty()) {
                var selection = getSelections().iterator().next();
                if (!(selection instanceof Path<?> path) || path.getParentPath() != root || path.getAlias() != null
                        || !(path.getModel() instanceof SingularAttribute<?, ?> attribute)) return null;
                column = attribute.getName();
            }
        } else {
            layout = SelectionLayout.capture(this, getSelections(), query.getOrderList(), operations);
            if (layout == null) return null;
        }
        var inputs = new ArrayList<Input>();
        for (var filter : getFilters()) {
            if (filter == restrictionGuard) continue;
            var input = comparisons == null ? null : comparisons.get(filter);
            if (input == null) return null;
            inputs.add(input);
        }
        if (layout == null && restrictions == null && inputs.isEmpty()) return null;
        var shape = new SelectionPlans.Shape(getClass(), getEntityClass(), result, column, layout, query.isDistinct(),
                inputs.stream().map(Input::shape).toList(),
                restrictions == null ? List.of() : restrictions.stream().map(Restriction::shape).toList());
        var session = getEntityManagerStateless();
        reused = true;
        var criteria = SelectionPlans.resolve(session.getFactory(), shape, () -> {
            reused = false;
            return compilePlan(shape, inputs);
        });
        var execution = SelectionPlans.execute(session, (CriteriaQuery<T>) criteria);
        for (int i = 0; i < inputs.size(); i++) {
            if (!inputs.get(i).shape().clock()) execution.setParameter("eaValue" + i, inputs.get(i).value());
        }
        return bindRestrictions(execution);
    }

    private CriteriaQuery<?> compilePlan(SelectionPlans.Shape shape, List<Input> inputs) {
        var cb = (HibernateCriteriaBuilder) getCriteriaBuilder();
        var query = cb.createQuery();
        var row = query.from(getEntityClass());
        if (shape.layout() == null) query.select(shape.column() == null ? row : row.get(shape.column()));
        else shape.layout().apply(cb, query, row);
        query.distinct(shape.distinct());
        var predicates = new ArrayList<Predicate>();
        for (int i = 0; i < inputs.size(); i++) {
            var comparison = inputs.get(i).shape();
            Path path = planPath(row, comparison.path());
            if (comparison.clock()) {
                Expression now = cb.function("statement_timestamp", comparison.type());
                predicates.add(comparison.operator() == Operand.GreaterThan
                        ? cb.greaterThan(path, now) : cb.lessThanOrEqualTo(path, now));
            } else {
                predicates.add(cb.equal(path, cb.parameter(comparison.type(), "eaValue" + i)));
            }
        }
        addRestrictions(query, row, predicates);
        return query.where(predicates.toArray(Predicate[]::new));
    }

    /**
     * Creates a query builder instance.
     */
    protected QueryBuilder() {
        // default constructor
    }

    /**
     * Trigger if select should happen
     *
     * @return if select should occur
     */
    @Override
    public boolean onSelect() {
        return true;
    }

    /**
     * Trigger events on the query when selects occur
     */
    @Override
    public void onSelectExecution(Mutiny.SelectionQuery<?> query) {
        // For inheritance
    }

    /**
     * Registers a non-recursive Common Table Expression (CTE) and constrains this entity query to the
     * rows produced by it, keeping the same fluent DSL.
     * <p>
     * The {@code definition} builder describes the CTE body (its {@code where(...)} filters). Its
     * identifier column becomes the CTE projection, and an outer {@code id IN (SELECT id FROM cte)}
     * predicate is added to this builder. The result is therefore a real, managed entity list - all
     * existing operations ({@code where}, {@code orderBy}, {@code groupBy}, {@code getAll},
     * {@code getCount}, projections) continue to work unchanged.
     * <p>
     * Generated SQL shape:
     * <pre>{@code WITH cte AS (SELECT e.id FROM entity e WHERE <definition>)
     * SELECT m.* FROM entity m WHERE m.id IN (SELECT cte.id FROM cte) AND <outer filters>}</pre>
     *
     * <pre>{@code
     * var activeOnly = new EntityClass().builder(session)
     *         .where("description", Operand.Equals, "ACTIVE");
     *
     * return new EntityClass().builder(session)
     *         .with("active_entities", activeOnly)
     *         .where("name", Operand.Like, "A%")
     *         .getAll();
     * }</pre>
     *
     * @param name       A logical name for the CTE (a unique one is generated when null/blank)
     * @param definition The builder that produces the CTE body
     * @return This builder, constrained by the CTE
     */
    @SuppressWarnings("unchecked")
    @NotNull
    public J with(String name, QueryBuilder<?, E, ?> definition) {
        String cteName = resolveCteName(name);
        HibernateCriteriaBuilder cb = (HibernateCriteriaBuilder) getCriteriaBuilder();
        Field idField = findIdField();
        String idName = idField.getName();
        Class<Object> idType = (Class<Object>) idField.getType();
        String idAlias = cteName + "_id";

        // CTE body: SELECT e.<id> FROM entity e WHERE <definition filters>
        JpaCriteriaQuery<Object> definitionQuery = cb.createQuery(idType);
        JpaRoot<E> definitionRoot = definitionQuery.from(getEntityClass());
        definition.setCriteriaQuery(definitionQuery);
        definition.reset(definitionRoot);
        Path<Object> idSelection = definitionRoot.get(idName);
        idSelection.alias(idAlias);
        definitionQuery.select(idSelection);
        List<Predicate> definitionFilters = new ArrayList<>(definition.getFilters());
        definitionQuery.where(definitionFilters.toArray(new Predicate[0]));

        // Register the CTE on this (entity-rooted) query and add an id IN (SELECT id FROM cte) filter
        JpaCriteriaQuery<?> mainQuery = (JpaCriteriaQuery<?>) getCriteriaQuery();
        JpaCteCriteria<Object> cte = mainQuery.with(cteName, definitionQuery);
        applyCteMembership(mainQuery, cte, idName, idAlias, idType);

        CteExpression<Object> expression =
                new CteExpression<>().setName(cteName).setDefinition(definition).setGeneratedCte(cte);
        getCtes().add(expression);
        return (J) this;
    }

    /**
     * Registers a recursive Common Table Expression (CTE) and constrains this entity query to the
     * identifiers it produces.
     * <p>
     * The {@code anchor} builder supplies the base member (projected to the entity identifier). The
     * {@code recursiveProducer} receives the materialised {@link JpaCteCriteria} so the recursive
     * member can reference the CTE itself - for example to walk a parent/child hierarchy. Members are
     * combined with {@code UNION ALL} when {@code unionAll} is {@code true}, otherwise
     * {@code UNION DISTINCT}. This is an advanced, lower-level entry point: the producer works directly
     * with the Hibernate criteria API.
     *
     * @param name              A logical name for the CTE (a unique one is generated when null/blank)
     * @param anchor            The builder that produces the anchor member
     * @param recursiveProducer Produces the recursive member, given the CTE self-reference
     * @param unionAll          {@code true} for UNION ALL, {@code false} for UNION DISTINCT
     * @return This builder, constrained by the recursive CTE
     */
    @SuppressWarnings("unchecked")
    @NotNull
    public J withRecursive(
            String name,
            QueryBuilder<?, E, ?> anchor,
            Function<JpaCteCriteria<Object>, AbstractQuery<Object>> recursiveProducer,
            boolean unionAll) {
        String cteName = resolveCteName(name);
        HibernateCriteriaBuilder cb = (HibernateCriteriaBuilder) getCriteriaBuilder();
        Field idField = findIdField();
        String idName = idField.getName();
        Class<Object> idType = (Class<Object>) idField.getType();
        String idAlias = cteName + "_id";

        // Anchor body: SELECT e.<id> FROM entity e WHERE <anchor filters>
        JpaCriteriaQuery<Object> anchorQuery = cb.createQuery(idType);
        JpaRoot<E> anchorRoot = anchorQuery.from(getEntityClass());
        anchor.setCriteriaQuery(anchorQuery);
        anchor.reset(anchorRoot);
        Path<Object> idSelection = anchorRoot.get(idName);
        idSelection.alias(idAlias);
        anchorQuery.select(idSelection);
        List<Predicate> anchorFilters = new ArrayList<>(anchor.getFilters());
        anchorQuery.where(anchorFilters.toArray(new Predicate[0]));

        JpaCriteriaQuery<?> mainQuery = (JpaCriteriaQuery<?>) getCriteriaQuery();
        JpaCteCriteria<Object> cte = unionAll
                ? mainQuery.withRecursiveUnionAll(cteName, anchorQuery, recursiveProducer)
                : mainQuery.withRecursiveUnionDistinct(cteName, anchorQuery, recursiveProducer);
        applyCteMembership(mainQuery, cte, idName, idAlias, idType);

        CteExpression<Object> expression = new CteExpression<>()
                .setName(cteName)
                .setRecursive(true)
                .setUnionAll(unionAll)
                .setDefinition(anchor)
                .setRecursiveProducer(recursiveProducer)
                .setGeneratedCte(cte);
        getCtes().add(expression);
        return (J) this;
    }

    /**
     * Filter any scalar path by a recursive, single-column set. The anchor must alias its
     * projection so the recursive member can reference it. UNION DISTINCT terminates cycles
     * when the projection is the identity of a visited node.
     */
    @SuppressWarnings("unchecked")
    public <T> J withRecursiveMembership(
            String name,
            Expression<T> target,
            JpaCriteriaQuery<T> anchor,
            Function<JpaCteCriteria<T>, AbstractQuery<T>> recursiveProducer) {
        getFilters().add(recursiveMembership(getCriteriaQuery(), name, target, anchor, recursiveProducer));
        return (J) this;
    }

    /** Register the CTE on the statement and build its membership predicate in the consuming query. */
    protected final <T> Predicate recursiveMembership(
            AbstractQuery<?> scope,
            String name,
            Expression<T> target,
            JpaCriteriaQuery<T> anchor,
            Function<JpaCteCriteria<T>, AbstractQuery<T>> recursiveProducer) {
        return recursiveMembership((JpaCriteriaQuery<?>) getCriteriaQuery(), scope, name, target, anchor, recursiveProducer);
    }

    protected final <T> Predicate recursiveMembership(
            JpaCriteriaQuery<?> main, AbstractQuery<?> scope, String name, Expression<T> target,
            JpaCriteriaQuery<T> anchor, Function<JpaCteCriteria<T>, AbstractQuery<T>> recursiveProducer) {
        String alias = anchor.getSelection().getAlias();
        if (alias == null || alias.isBlank()) {
            throw new IllegalArgumentException("Recursive membership requires an aliased anchor column");
        }
        String cteName = resolveCteName(name);
        JpaCteCriteria<T> cte = main.withRecursiveUnionDistinct(cteName, anchor, recursiveProducer);
        JpaSubQuery<T> ids = (JpaSubQuery<T>) scope.subquery(anchor.getResultType());
        ids.select(ids.from(cte).get(alias));
        if (main == getCriteriaQuery()) {
            getCtes().add(new CteExpression<T>().setName(cteName).setRecursive(true).setUnionAll(false)
                    .setRecursiveProducer(recursiveProducer).setGeneratedCte(cte));
        }
        return target.in(ids);
    }

    /**
     * Adds the {@code <id> IN (SELECT <idAlias> FROM cte)} membership predicate against this builder's
     * root using a sub-query over the registered CTE.
     */
    @SuppressWarnings("unchecked")
    private void applyCteMembership(
            JpaCriteriaQuery<?> mainQuery,
            JpaCteCriteria<Object> cte,
            String idName,
            String idAlias,
            Class<Object> idType) {
        JpaSubQuery<Object> sub = (JpaSubQuery<Object>) mainQuery.subquery(idType);
        JpaRoot<Object> cteSubRoot = sub.from(cte);
        sub.select(cteSubRoot.get(idAlias));
        getFilters().add(getRoot().get(idName).in(sub));
    }

    /**
     * Registers a recursive Common Table Expression that walks an adjacency-list hierarchy and
     * constrains this query to every entity reachable from the anchor set.
     * <p>
     * This is the ergonomic, fully-managed recursive entry point. The {@code anchor} builder selects
     * the starting rows (for example the roots, or a single subtree root). The CTE then repeatedly
     * joins children to the working set using {@code childAttribute.equals(parentIdAttribute)} where
     * {@code parentAttribute} is the self-referencing attribute on the entity that holds the parent's
     * identifier value (a scalar FK column, dot-paths supported for associations such as
     * {@code "parent.id"}).
     * <p>
     * Generated SQL shape:
     * <pre>{@code WITH RECURSIVE tree(id) AS (
     *     SELECT e.id FROM entity e WHERE <anchor>          -- anchor member
     *     UNION ALL
     *     SELECT c.id FROM entity c, tree WHERE c.parent_id = tree.id  -- recursive member
     * )
     * SELECT m.* FROM entity m WHERE m.id IN (SELECT tree.id FROM tree)}</pre>
     *
     * <pre>{@code
     * var roots = new CategoryNode().builder(session)
     *         .where("id", Operand.Equals, "1");
     *
     * return new CategoryNode().builder(session)
     *         .withRecursiveHierarchy("subtree", roots, "parentId")
     *         .getAll();   // node 1 and all its descendants
     * }</pre>
     *
     * @param name            A logical name for the CTE (a unique one is generated when null/blank)
     * @param anchor          The builder selecting the anchor (starting) rows
     * @param parentAttribute The self-referencing attribute holding the parent identifier
     * @return This builder, constrained by the recursive hierarchy CTE
     */
    @SuppressWarnings("unchecked")
    @NotNull
    public J withRecursiveHierarchy(String name, QueryBuilder<?, E, ?> anchor, String parentAttribute) {
        String cteName = resolveCteName(name);
        HibernateCriteriaBuilder cb = (HibernateCriteriaBuilder) getCriteriaBuilder();
        Field idField = findIdField();
        String idName = idField.getName();
        Class<Object> idType = (Class<Object>) idField.getType();
        String idAlias = cteName + "_id";
        Class<E> entityClass = getEntityClass();

        // Anchor member: SELECT e.<id> FROM entity e WHERE <anchor filters>
        JpaCriteriaQuery<Object> anchorQuery = cb.createQuery(idType);
        JpaRoot<E> anchorRoot = anchorQuery.from(entityClass);
        anchor.setCriteriaQuery(anchorQuery);
        anchor.reset(anchorRoot);
        Path<Object> anchorId = anchorRoot.get(idName);
        anchorId.alias(idAlias);
        anchorQuery.select(anchorId);
        anchorQuery.where(new ArrayList<>(anchor.getFilters()).toArray(new Predicate[0]));

        JpaCriteriaQuery<?> mainQuery = (JpaCriteriaQuery<?>) getCriteriaQuery();

        // Recursive member: SELECT c.<id> FROM entity c, cte WHERE c.<parent> = cte.<idAlias>
        Function<JpaCteCriteria<Object>, AbstractQuery<Object>> recursiveProducer = cteRef -> {
            JpaCriteriaQuery<Object> recursive = cb.createQuery(idType);
            JpaRoot<E> child = recursive.from(entityClass);
            JpaRoot<Object> parentRef = recursive.from(cteRef);
            Path<Object> childId = child.get(idName);
            childId.alias(idAlias);
            recursive.select(childId);
            recursive.where(cb.equal(traversePath(child, parentAttribute), parentRef.get(idAlias)));
            return recursive;
        };

        JpaCteCriteria<Object> cte = mainQuery.withRecursiveUnionAll(cteName, anchorQuery, recursiveProducer);
        applyCteMembership(mainQuery, cte, idName, idAlias, idType);

        CteExpression<Object> expression = new CteExpression<>()
                .setName(cteName)
                .setRecursive(true)
                .setUnionAll(true)
                .setDefinition(anchor)
                .setRecursiveProducer(recursiveProducer)
                .setGeneratedCte(cte);
        getCtes().add(expression);
        return (J) this;
    }

    /**
     * Traverses a dot-separated attribute path from the given root.
     *
     * @param root The starting from-node
     * @param path The dot-separated attribute path
     * @return The resolved path expression
     */
    private Path<Object> traversePath(From<?, ?> root, String path) {
        Path<?> current = root;
        for (String segment : path.split("\\.")) {
            current = current.get(segment);
        }
        //noinspection unchecked
        return (Path<Object>) current;
    }

    /**
     * Locates the {@link jakarta.persistence.Id} annotated field on the entity hierarchy.
     *
     * @return The identifier field
     */
    private Field findIdField() {
        Class<?> current = getEntityClass();
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                if (field.isAnnotationPresent(jakarta.persistence.Id.class)) {
                    return field;
                }
            }
            current = current.getSuperclass();
        }
        throw new com.entityassist.EntityAssistException(
                "No @Id field found on " + getEntityClass().getName() + " - CTE support requires a single @Id field");
    }

    /**
     * Resolves the CTE name, generating a stable unique one when none is supplied.
     *
     * @param name The requested name, may be {@code null} or blank
     * @return A non-blank CTE name
     */
    private String resolveCteName(String name) {
        if (!Strings.isNullOrEmpty(name)) {
            return name;
        }
        return "cte_" + Integer.toHexString(System.identityHashCode(this)) + "_"
                + getCtes().size();
    }

    /**
     * Returns a long of the count for the given builder
     *
     * @return Uni with a Long result, or a failure if onSelect() returns false
     */
    @Override
    public Uni<Long> getCount() {
        select();
        if (onSelect()) {
            Mutiny.SelectionQuery<Long> query = getQueryCount();
            applyCache(query);
            applyReadOnly(query);
            onSelectExecution(query);
            return query.getSingleResult();
        }
        return Uni.createFrom()
                .failure(new NoResultException("No results found for the given criteria - onSelect() returned false"));
    }

    /** Finalize fixed, parameterized criteria without binding a session or invoking execution hooks. */
    protected final JpaCriteriaQuery<?> selectionCriteria() {
        select();
        if (!onSelect()) {
            throw new NoResultException("Selection rejected by onSelect()");
        }
        return (JpaCriteriaQuery<?>) getCriteriaQuery();
    }

    /** Build a criteria-only existence check for a fixed definition. */
    protected final CriteriaQuery<Boolean> existsCriteria() {
        return selectionCriteria().createExistsQuery();
    }

    @Override
    public Uni<Boolean> exists() {
        CriteriaQuery<Boolean> criteria;
        try {
            criteria = existsCriteria();
        } catch (NoResultException rejected) {
            return Uni.createFrom().failure(rejected);
        }
        Mutiny.SelectionQuery<Boolean> query = createSelectionQuery(criteria);
        applyCache(query);
        applyReadOnly(query);
        onSelectExecution(query);
        return query.getSingleResult();
    }

    /**
     * Returns the generated query, always created new
     *
     * @param <T> Any type returned
     * @return A built typed query
     */
    @Override
    public <T> Mutiny.SelectionQuery<T> getQuery() {
        select();
        return createSelectionQuery(getCriteriaQuery());
    }

    /**
     * Returns the query for a count, always created new
     *
     * @param <T> Any type returned
     * @return A built typed query
     */
    @Override
    public <T> Mutiny.SelectionQuery<T> getQueryCount() {
        select();
        var criteria = ((JpaCriteriaQuery<?>) getCriteriaQuery()).createCountQuery();
        return (Mutiny.SelectionQuery<T>) createSelectionQuery(criteria);
    }

    private <T> Mutiny.SelectionQuery<T> createSelectionQuery(CriteriaQuery<T> criteria) {
        return bindRestrictions(isStateless()
                ? getEntityManagerStateless().createQuery(criteria)
                : getEntityManager().createQuery(criteria));
    }

    /**
     * Prepares the select statement
     *
     * @return This
     */
    @SuppressWarnings({"UnusedReturnValue"})
    @NotNull
    private J select() {
        if (isProjectionScoped()) throw new IllegalStateException("Only the owning projection can execute");
        if (restrictions != null && (isDelete() || isUpdate())) {
            throw new IllegalStateException("Selection restrictions cannot be used for bulk mutations");
        }
        if (!selected) {
            getJoins().forEach(this::processJoins);
            if (!isDelete() && !isUpdate()) {
                processCriteriaQuery();
            } else if (isDelete()) {
                CriteriaDelete<E> cq = getCriteriaDelete();
                List<Predicate> allWheres = new ArrayList<>(getFilters());
                Predicate[] preds = new Predicate[allWheres.size()];
                preds = allWheres.toArray(preds);
                cq.where(preds);
            } else if (isUpdate()) {
                CriteriaUpdate<E> cq = getCriteriaUpdate();
                List<Predicate> allWheres = new ArrayList<>(getFilters());
                Predicate[] preds = new Predicate[allWheres.size()];
                preds = allWheres.toArray(preds);
                cq.where(preds);
            }
        }
        selected = true;
        return (J) this;
    }

    /**
     * Physically applies the cache attributes to the query
     * <p>
     * Adds cacheable, cache region, and sets persistence cache retrieve mode as use, and store mode as use
     *
     * @param query The query to apply to
     */
    private void applyCache(Mutiny.SelectionQuery<?> query) {
        if (!Strings.isNullOrEmpty(getCacheName())) {
            query.setCacheable(true);
            query.setCacheRegion(getCacheRegion());
            query.setCacheRetrieveMode(CacheRetrieveMode.USE);
            query.setCacheStoreMode(CacheStoreMode.USE);
        }
    }

    /**
     * Applies read-only tuning to the query when {@link #isReadOnly()} is enabled.
     * <p>
     * Read-only queries skip Hibernate's dirty-state snapshot retention and the pre-query
     * auto-flush ({@link QueryFlushMode#NO_FLUSH}), reducing CPU and GC for read-heavy paths such as
     * GraphQL data fetchers. Opt-in and additive — does nothing unless {@code setReadOnly(true)}
     * was called on the builder.
     *
     * @param query The query to apply to
     */
    private void applyReadOnly(Mutiny.SelectionQuery<?> query) {
        if (isReadOnly()) {
            query.setReadOnly(true);
            query.setFlushMode(QueryFlushMode.NO_FLUSH);
        }
    }

    /**
     * Builds up the criteria query to perform (Criteria Query Only)
     */
    private void processCriteriaQuery() {
        CriteriaQuery<E> cq = getCriteriaQuery();
        List<Predicate> allWheres = new ArrayList<>(getFilters());
        if (restrictions != null) {
            allWheres.removeIf(filter -> filter == restrictionGuard);
            addRestrictions((JpaCriteriaQuery<?>) cq, getRoot(), allWheres);
        }
        Predicate[] preds = new Predicate[allWheres.size()];
        preds = allWheres.toArray(preds);
        getCriteriaQuery().where(preds);
        if (!getGroupBys().isEmpty()) {
            cq.groupBy(List.copyOf(getGroupBys()));
        }
        if (!getHavingExpressions().isEmpty()) {
            cq.having(getHavingExpressions().stream()
                    .map(expression -> (Expression<Boolean>) expression)
                    .toList());
        }

        if (!getOrderBys().isEmpty()) {
            List<Order> orderBys = new ArrayList<>();
            getOrderBys().forEach((key, value) -> orderBys.add(processOrderBys(key, value)));
            orderBys.addAll(cq.getOrderList());
            cq.orderBy(orderBys);
        }

        if (getSelections().isEmpty()) {
            getCriteriaQuery().select(getRoot());
        } else if (getSelections().size() > 1) {
            if (getConstruct() != null) {
                ArrayList<Selection<?>> aS = new ArrayList<>(getSelections());
                Selection<?>[] selections = aS.toArray(new Selection[0]);
                CompoundSelection<?> cs = getCriteriaBuilder().construct(getConstruct(), selections);
                getCriteriaQuery().select(cs);
            } else {
                getCriteriaQuery().multiselect(new ArrayList<>(getSelections()));
            }
        } else {
            getSelections().forEach(a -> getCriteriaQuery().select(a));
        }
    }

    /**
     * Processes the order bys into the given query
     *
     * @param key   The attribute to apply
     * @param value The value to use
     */
    private Order processOrderBys(Attribute<?, ?> key, OrderByType value) {
        //noinspection EnhancedSwitchMigration
        switch (value) {
            case DESC: {
                if (isSingularAttribute(key)) {
                    return getCriteriaBuilder().desc(getRoot().get((SingularAttribute<?, ?>) key));
                } else if (isPluralOrMapAttribute(key)) {
                    return getCriteriaBuilder().desc(getRoot().get((PluralAttribute<?, ?, ?>) key));
                }
                return getCriteriaBuilder().desc(getRoot().get((SingularAttribute<?, ?>) key));
            }
            case ASC:
            default: {
                if (isSingularAttribute(key)) {
                    return getCriteriaBuilder().asc(getRoot().get((SingularAttribute<?, ?>) key));
                } else if (isPluralOrMapAttribute(key)) {
                    return getCriteriaBuilder().asc(getRoot().get((PluralAttribute<?, ?, ?>) key));
                }
                return getCriteriaBuilder().asc(getRoot().get((SingularAttribute<?, ?>) key));
            }
        }
    }

    /**
     * Processors the join section
     *
     * @param executor Processes the joins into the expression
     */
    private void processJoins(JoinExpression<?, ?, ?> executor) {
        Attribute<?, ?> value = executor.getAttribute();
        JoinType jt = executor.getJoinType();
        List<Predicate> onClause = new ArrayList<>();
        if (executor.getOnBuilder() != null) {
            executor.getOnBuilder().select();
            onClause.addAll(executor.getOnBuilder().getFilters());
        }

        Join<?, ?> join;
        if (executor.getGeneratedRoot() == null) {
            join = getRoot().join(value.getName(), jt);
        } else {
            // join = getRoot().join(value.getName(), jt);
            join = executor.getGeneratedRoot();
        }
        if (!onClause.isEmpty()) {
            join = join.on(onClause.toArray(new Predicate[] {}));
        }
        QueryBuilder<?, ?, ?> key = executor.getExecutor();
        if (key != null) {
            key.reset(join);
            key.select();
            getSelections().addAll(key.getSelections());
            getFilters().addAll(key.getFilters());
            getOrderBys().putAll(key.getOrderBys());
        }
    }

    /**
     * Returns the result set as a stream
     *
     * @param resultType The result type
     * @param <T>        The Class for the type to gerenify
     * @return Uni with a list of results, or a failure if onSelect() returns false
     */
    @Override
    @SuppressWarnings({"Duplicates", "unused"})
    public <T> Uni<List<T>> getResultStream(Class<T> resultType) {
        if (!selected) {
            select();
        }
        if (onSelect()) {
            Mutiny.SelectionQuery<T> query = getQuery();
            applyCache(query);
            applyReadOnly(query);
            if (getMaxResults() != null) {
                query.setMaxResults(getMaxResults());
            }
            if (getFirstResults() != null) {
                query.setFirstResult(getFirstResults());
            }
            onSelectExecution(query);
            return query.getResultList();
        }
        return Uni.createFrom()
                .failure(new NoResultException("No results found for the given criteria - onSelect() returned false"));
    }

    /**
     * Returns a non-distinct list and returns an empty optional if a non-unique-result exception is thrown
     *
     * @return An optional of the result
     */
    @Override
    public Uni<E> get() {
        return get(this.returnFirst);
    }

    /**
     * Returns the first result returned
     *
     * @param returnFirst If the first should be returned in the instance of many results
     * @return Optional of the required object
     */
    @Override
    @NotNull
    public Uni<E> get(boolean returnFirst) {
        this.returnFirst = returnFirst;
        return get(getEntityClass());
    }

    /**
     * Returns the runtime builder class.
     *
     * @return The concrete builder class
     */
    public Class<J> getMeClass() {
        return (Class<J>) getClass();
    }

    /**
     * Returns a list (distinct or not) and returns an empty optional if returns a list, or will simply return the first result found from
     * a list with the same criteria
     *
     * @return Optional of the given class type (which should be a select column)
     */
    @Override
    @SuppressWarnings({"unused"})
    @NotNull
    public <T> Uni<T> get(@NotNull Class<T> asType) {
        return singleResult(false);
    }

    @Override
    public Uni<E> getOrNull() {
        return getOrNull(getEntityClass());
    }

    @Override
    public <T> Uni<T> getOrNull(Class<T> asType) {
        return singleResult(true);
    }

    private <T> Uni<T> singleResult(boolean nullable) {
        if (!selected) {
            select();
        }
        if (onSelect()) {
            Mutiny.SelectionQuery<T> query = getQuery();
            if (getMaxResults() != null) {
                query.setMaxResults(getMaxResults());
            } else {
                query.setMaxResults(1);
            }
            if (getFirstResults() != null) {
                query.setFirstResult(getFirstResults());
            }
            applyCache(query);
            applyReadOnly(query);
            onSelectExecution(query);
            Uni<T> result = nullable ? query.getSingleResultOrNull() : query.getSingleResult();
            return result
                    .onFailure(NonUniqueResultException.class)
                    .invoke(a -> log.fatal(
                            "getSingle instead of getAll, or filters not correct getSingleResult - "
                                    + getEntityClass().getCanonicalName() + " - " + getMeClass(),
                            a))
                    .invoke(res -> {
                        if (res instanceof BaseEntity) ((BaseEntity<?, ?, ?>) res).setFake(false);
                    });
        }
        return Uni.createFrom().failure(new NoResultException("No results found for the given criteria"));
    }

    /**
     * If this builder is configured to return the first row
     *
     * @return If the first record must be returned
     */
    @Override
    @SuppressWarnings("WeakerAccess")
    public boolean isReturnFirst() {
        return returnFirst;
    }

    /**
     * If a Non-Unique Exception is thrown re-run the query as a list and return the first item
     *
     * @param returnFirst if must return first
     * @return J
     */
    @Override
    @SuppressWarnings({"unchecked", "unused"})
    @NotNull
    public @org.jspecify.annotations.NonNull J setReturnFirst(boolean returnFirst) {
        this.returnFirst = returnFirst;
        return (J) this;
    }

    /**
     * Returns a list of entities from a distinct or non distinct list
     *
     * @return A list of entities returned
     */
    @Override
    public Uni<List<E>> getAll() {
        return getAll(getEntityClass());
    }

    /**
     * Returns the list as the selected class type (for when specifying single select columns)
     *
     * @param returnClassType Returns a list of a given column
     * @param <T>             The type of the column returned
     * @return Uni with a list of the given column type, or a failure if onSelect() returns false
     */
    @Override
    @SuppressWarnings({"Duplicates", "unused"})
    @NotNull
    public <T> Uni<List<T>> getAll(Class<T> returnClassType) {
        Mutiny.SelectionQuery<T> planned = plannedList(returnClassType);
        if (planned == null && !selected) select();
        if (onSelect()) {
            Mutiny.SelectionQuery<T> query = planned == null ? getQuery() : planned;
            applyCache(query);
            applyReadOnly(query);
            if (getMaxResults() != null) {
                query.setMaxResults(getMaxResults());
            }
            if (getFirstResults() != null) {
                query.setFirstResult(getFirstResults());
            }
            onSelectExecution(query);
            return query.getResultList().invoke(res -> {
                for (T result : res) {
                    if (result instanceof BaseEntity<?, ?, ?> entity) {
                        entity.setFake(false);
                    }
                }
            });
        }
        return Uni.createFrom()
                .failure(new NoResultException(
                        "Query could not run for the given criteria - onSelect() returned false"));
    }

    /**
     * Returns the number of rows affected by the delete.
     * <p>
     * Bulk Delete Operation
     * <p>
     * WARNING : Be very careful if you haven't added a filter this will truncate the table or throw a unsupported exception if no filters.
     *
     * @return number of results deleted
     */
    @Override
    public Uni<Integer> delete() {
        if (getFilters().isEmpty()) {
            throw new UnsupportedOperationException(
                    "Calling the delete method with no filters. This will truncate the table. Rather call truncate()");
        }
        CriteriaDelete<E> deletion = getCriteriaBuilder().createCriteriaDelete(getEntityClass());
        reset(deletion.from(getEntityClass()));
        setCriteriaDelete(deletion);
        select();
        if (isStateless()) {
            return getEntityManagerStateless().createQuery(deletion).executeUpdate();
        } else return getEntityManager().createQuery(deletion).executeUpdate();
    }

    /**
     * Deletes the given entity through the entity manager
     *
     * @param entity Deletes through the entity manager
     * @return This
     */
    @Override
    public Uni<E> delete(E entity) {
        if (isStateless()) {
            return getEntityManagerStateless().delete(entity).map(_ -> entity);
        }
        return getEntityManager().remove(entity).map(_ -> entity);
    }

    /**
     * Returns the number of rows affected by the delete.
     * WARNING : Be very careful if you haven't added a filter this will truncate the table or throw a unsupported exception if no filters.
     *
     * @return The number of records deleted
     */
    @Override
    @SuppressWarnings({"unused"})
    public Uni<Integer> truncate() {
        CriteriaDelete<E> deletion = getCriteriaBuilder().createCriteriaDelete(getEntityClass());
        setCriteriaDelete(deletion);
        reset(deletion.from(getEntityClass()));
        getFilters().clear();
        select();
        if (isStateless()) {
            return getEntityManagerStateless().createQuery(deletion).executeUpdate();
        } else return getEntityManager().createQuery(deletion).executeUpdate();
    }
}

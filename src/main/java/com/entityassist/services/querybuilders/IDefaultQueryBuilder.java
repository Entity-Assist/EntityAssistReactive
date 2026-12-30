package com.entityassist.services.querybuilders;

import com.entityassist.BaseEntity;
import com.entityassist.enumerations.Operand;
import com.entityassist.enumerations.OrderByType;
import com.entityassist.querybuilder.QueryBuilder;
import com.entityassist.querybuilder.builders.IFilterExpression;
import com.entityassist.querybuilder.builders.JoinExpression;
import com.entityassist.services.entities.IDefaultEntity;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.metamodel.Attribute;
import jakarta.validation.constraints.NotNull;

import java.io.Serializable;
import java.util.Collection;
import java.util.Map;
import java.util.Set;

/**
 * Fluent DSL SPI for composing criteria queries before execution.
 * Covers filtering, joins, ordering, grouping, projections, and aggregate selection.
 *
 * @param <J> The concrete builder type (CRTP self-reference)
 * @param <E> The entity type handled by this builder
 * @param <I> The entity ID type
 */
@SuppressWarnings({"UnusedReturnValue", "unused", "rawtypes"})
public interface IDefaultQueryBuilder<
                J extends IDefaultQueryBuilder<J, E, I>, E extends IDefaultEntity<E, J, I>, I extends Serializable>
        extends IQueryBuilderRoot<J, E, I> {
    /**
     * PostgreSQL time at the start of the executing statement. Each execution gets a fresh
     * value, even when the criteria were built earlier or the transaction spans multiple statements.
     *
     * @param type mapped temporal type of the compared column
     * @param <T> Java temporal type
     * @return a database expression, independent of the application clock
     */
    default <T extends java.time.temporal.Temporal> Expression<T> statementTime(Class<T> type) {
        return getCriteriaBuilder().function("statement_timestamp", type);
    }

    /** SQL function with explicit result type and ordered argument expressions. */
    default <T> Expression<T> function(String name, Class<T> type, Expression<?>... arguments) {
        return getCriteriaBuilder().function(name, type, arguments);
    }

    /** Group by a path, including joined paths, or a computed expression. */
    @SuppressWarnings("unchecked")
    default J groupBy(Expression<?> expression) {
        getGroupBys().add(expression);
        return (J) this;
    }

    /** Append an expression sort. Attribute sorts precede expression sorts. */
    @SuppressWarnings("unchecked")
    default J orderBy(Expression<?> expression, OrderByType direction) {
        var cb = getCriteriaBuilder();
        var query = getCriteriaQuery();
        var orders = new java.util.ArrayList<jakarta.persistence.criteria.Order>(query.getOrderList());
        orders.add(direction == OrderByType.DESC ? cb.desc(expression) : cb.asc(expression));
        query.orderBy(orders);
        return (J) this;
    }

    /**
     * Selects the minimum count distinct of the root object (select distinct count(*))
     *
     * @return This
     */
    J selectCountDistinct();

    /**
     * Gets my given root
     *
     * @return The From object that is being used
     */
    From getRoot();

    /**
     * Sets the root of this builder
     *
     * @param root The FROM to use
     * @return this
     */
    J setRoot(From<?, ?> root);

    /**
     * Where the "id" field is in
     *
     * @param id Finds by ID
     * @return This (Use get to return results)
     */
    J find(I id);

    /**
     * Where the "id" field is in
     *
     * @param id Finds by ID
     * @return This (Use get to return results)
     */
    J find(Collection<I> id);

    /**
     * Returns the collection of filters that are going to be applied in build
     *
     * @return A set of predicates
     */
    Set<Predicate> getFilters();

    /**
     * Selects the minimum count of the root object (select count(*))
     *
     * @return This
     */
    J selectCount();

    /**
     * Joins the given builder with an inner join and no associated builder
     *
     * @param attribute The given attribute to join on
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This object - Configure each joins filters separately in their builders
     */
    <X, Y> J join(Attribute<X, Y> attribute);

    /**
     * Joins the given builder with the given builder and build type
     *
     * @param attribute      The given attribute to join on
     * @param builder        A Query Builder object that contains the construct of the query
     * @param joinType       The type of join to apply
     * @param joinExpression The join expression configuration
     * @param <X>            The attribute entity type
     * @param <Y>            The attribute field type
     * @return This
     */
    <X, Y> J join(Attribute<X, Y> attribute, QueryBuilder builder, JoinType joinType, JoinExpression joinExpression);

    /**
     * Joins the given builder with the given builder and build type
     *
     * @param attribute The given attribute to join on
     * @param builder   A Query Builder object that contains the construct of the query
     * @param joinType  The type of join to apply
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J join(Attribute<X, Y> attribute, QueryBuilder<?, ?, ?> builder, JoinType joinType);

    /**
     * Joins the given builder with the given builder and build type
     *
     * @param attribute      The given attribute to join on
     * @param builder        A Query Builder object that contains the construct of the query
     * @param joinType       The type of join to apply
     * @param onClauses      A Query Builder containing the on-clause filters
     * @param joinExpression The join expression configuration
     * @param <X>            The attribute entity type
     * @param <Y>            The attribute field type
     * @return This
     */
    <X, Y> J join(
            Attribute<X, Y> attribute,
            QueryBuilder builder,
            JoinType joinType,
            QueryBuilder onClauses,
            JoinExpression joinExpression);

    /**
     * Joins the given builder with the given builder and build type
     *
     * @param attribute The given attribute to join on
     * @param builder   A Query Builder object that contains the construct of the query
     * @param joinType  The type of join to apply
     * @param onClauses A Query Builder containing the on-clause filters
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J join(Attribute<X, Y> attribute, QueryBuilder builder, JoinType joinType, QueryBuilder onClauses);

    /**
     * Joins the given builder in an inner join with the given builder
     *
     * @param attribute The given attribute to join on
     * @param builder   A Query Builder object that contains the construct of the query
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J join(Attribute<X, Y> attribute, QueryBuilder builder);

    /**
     * Joins the given builder With the given join type and no associated builder
     *
     * @param attribute The given attribute to join on
     * @param joinType  The type of join to apply
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J join(Attribute<X, Y> attribute, JoinType joinType);

    /**
     * Joins the given builder With the given join type and no associated builder
     *
     * @param attribute      The given attribute to join on
     * @param joinType       The type of join to apply
     * @param joinExpression The join expression configuration
     * @param <X>            The attribute entity type
     * @param <Y>            The attribute field type
     * @return This
     */
    <X, Y> J join(Attribute<X, Y> attribute, JoinType joinType, JoinExpression joinExpression);

    /**
     * Where the field name is equal to the value
     *
     * @param fieldName The field name
     * @param value     The value to use - Collection, Arrays, etc
     * @return This
     */
    J in(String fieldName, Object value);

    /**
     * Where the field name is equal to the value
     *
     * @param fieldName The field name
     * @param value     The value to use - Collection, Arrays, etc
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J in(Attribute<X, Y> fieldName, Y value);

    /**
     * Where the field name is equal to the value
     *
     * @param fieldName The field name
     * @param value     The value to use - Collection, Arrays, etc
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J in(Attribute<X, Y> fieldName, Collection<Y> value);

    /**
     * Where the field name is equal to the value
     *
     * @param fieldName The field name
     * @param value     The value to use - Collection, Arrays, etc
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J in(Attribute<X, Y> fieldName, Y[] value);

    /**
     * Where the operand is the type of collection or list using a dot-separated attribute path
     *
     * @param attributePath Dot-separated path to the attribute
     * @param operator      The operand to use
     * @param value         The values to use
     * @param <X>           The attribute type
     * @param <Y>           The field value type
     * @return This
     */
    <X, Y> J where(@NotNull String attributePath, Operand operator, Y[] value);

    /**
     * Where the operand is the type of collection or list using a dot-separated attribute path
     *
     * @param attributePath Dot-separated path to the attribute
     * @param operator      The operand to use
     * @param value         The values to use
     * @param <X>           The attribute type
     * @param <Y>           The field value type
     * @return This
     */
    <X, Y> J where(@NotNull String attributePath, Operand operator, Collection<Y> value);

    /**
     * Performs a filter on the database using a dot-separated attribute path
     *
     * @param attributePath Dot-separated path to the attribute
     * @param operator      The operand to use
     * @param value         The value to apply
     * @param <X>           The attribute type
     * @param <Y>           The attribute value type
     * @return This object
     */
    <X, Y> J where(@NotNull String attributePath, Operand operator, Y value);

    /**
     * Where the operand is the type of collection or list
     *
     * @param attribute Select column
     * @param operator  The operand to use
     * @param value     The value to use
     * @param <X>       The the attribute column type
     * @param <Y>       The field value type
     * @return This
     */
    <X, Y> J where(Attribute<X, Y> attribute, Operand operator, Y[] value);

    /**
     * Where the operand is the type of collection or list
     *
     * @param attribute Select column
     * @param operator  The operand to use
     * @param value     The value to use
     * @param <X>       The the attribute column type
     * @param <Y>       The field value type
     * @return This
     */

    //	<X, Y> J where(Expression<X> attribute, Operand operator, Y[] value);

    /**
     * Where the operand is the type of collection or list
     *
     * @param attribute The column to where on
     * @param operator  The operand to use
     * @param value     The value to apply
     * @param <X>       The attribute type
     * @param <Y>       The attribute value type
     * @return This
     */
    <X, Y> J where(Attribute<X, Y> attribute, Operand operator, Collection<Y> value);

    /**
     * Performs a filter on the database with the where clauses
     *
     * @param attribute The attribute to be used
     * @param operator  The operand to use
     * @param value     The value to apply (Usually serializable)
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This object
     */
    <X, Y> J where(Attribute<X, Y> attribute, Operand operator, Y value);

    /**
     * Performs a filter on the database with the where clauses
     *
     * @param attribute The attribute to be used
     * @param operator  The operand to use
     * @param value     The value to apply (Usually serializable)
     * @return This object
     */

    //	<X, Y> J where(Expression<X> attribute, Operand operator, Y value);

    /**
     * Gets the cache region for this query
     *
     * @return The applied cache region or null
     */
    String getCacheRegion();

    /**
     * Sets a cache region for this query
     *
     * @param cacheRegion To a cache region
     * @return This
     */
    J setCacheRegion(String cacheRegion);

    /**
     * Orders by column ascending
     *
     * @param orderBy Which attribute to order by
     * @param <X>     The attribute entity type
     * @param <Y>     The attribute field type
     * @return This
     */
    <X, Y> J orderBy(Attribute<X, Y> orderBy);

    /**
     * Adds an order by column to the query
     *
     * @param orderBy   Order by which column
     * @param direction The direction to apply
     * @param <X>       The attribute entity type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J orderBy(Attribute<X, Y> orderBy, OrderByType direction);

    /**
     * Returns the current list of order by's
     *
     * @return A map of attributes and order by types
     */
    Map<Attribute<?, ?>, OrderByType> getOrderBys();

    /**
     * Selects a given column
     *
     * @param selectColumn The column to group by
     * @param <X>          The attribute entity type
     * @param <Y>          The attribute field type
     * @return This
     */
    <X, Y> J groupBy(Attribute<X, Y> selectColumn);

    /**
     * Returns the current list of group by's
     *
     * @return A set of expressions
     */
    Set<Expression<?>> getGroupBys();

    /**
     * Resets to the given new root and reconstructs the query filters
     *
     * @param newRoot A FROM object to reset to
     */
    void reset(From newRoot);

    /**
     * Gets the havingExpressions list for this builder
     *
     * @return A set of expressions for the havingExpressions clause
     */
    Set<Expression<?>> getHavingExpressions();

    /**
     * Returns a set of the where expressions
     *
     * @return A set of IFilterExpressions
     */
    Set<IFilterExpression> getWhereExpressions();

    /**
     * Selects a given column
     *
     * @param selectColumn The given column from the static metadata
     * @return This
     */
    J selectColumn(Expression selectColumn);

    /**
     * Selects a given column with an alias
     *
     * @param selectColumn The given column from the static metadata
     * @param aliasName    The alias name for the selection
     * @return This
     */
    J selectColumn(Expression selectColumn, String aliasName);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectAverage(Expression attribute);

    /**
     * Selects the average of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectAverage(Expression attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectCount(Expression attribute);

    /**
     * Selects the count of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectCount(Expression attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return this
     */
    J selectCountDistinct(Expression attribute);

    /**
     * Selects the count distinct of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectCountDistinct(Expression attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectMax(Expression attribute);

    /**
     * Selects the max of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectMax(Expression attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectMin(Expression attribute);

    /**
     * Selects the min of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectMin(Expression attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectSum(Expression attribute);

    /**
     * Selects the sum of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectSum(Expression attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectSumAsDouble(Expression attribute);

    /**
     * Selects the sum of a column as a double with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectSumAsDouble(Expression attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectSumAsLong(Expression attribute);

    /**
     * Selects the sum of a column as a long with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectSumAsLong(Expression attribute, String alias);

    /**
     * Selects a given column
     *
     * @param selectColumn The given column from the static metadata
     * @return This
     */
    J selectColumn(Attribute selectColumn);

    /**
     * Selects a given column with an alias
     *
     * @param selectColumn The given column from the static metadata
     * @param alias        The alias name for the selection
     * @return This
     */
    J selectColumn(Attribute selectColumn, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectAverage(Attribute attribute);

    /**
     * Selects the average of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectAverage(Attribute attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectCount(Attribute attribute);

    /**
     * Selects the count of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectCount(Attribute attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return this
     */
    J selectCountDistinct(Attribute attribute);

    /**
     * Selects the count distinct of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectCountDistinct(Attribute attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectMax(Attribute attribute);

    /**
     * Selects the max of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectMax(Attribute attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectMin(Attribute attribute);

    /**
     * Selects the min of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectMin(Attribute attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectSum(Attribute attribute);

    /**
     * Selects the sum of a column with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectSum(Attribute attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectSumAsDouble(Attribute attribute);

    /**
     * Selects the sum of a column as a double with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectSumAsDouble(Attribute attribute, String alias);

    /**
     * Selects the minimum min() of a column
     *
     * @param attribute A given column from static metadata
     * @return This
     */
    J selectSumAsLong(Attribute attribute);

    /**
     * Selects the sum of a column as a long with an alias
     *
     * @param attribute A given column from static metadata
     * @param alias     The alias name for the selection
     * @return This
     */
    J selectSumAsLong(Attribute attribute, String alias);

    /**
     * Returns the map of join executors
     *
     * @return Returns a set of join expressions
     */
    @NotNull
    Set<JoinExpression<?, ?, ?>> getJoins();

    /**
     * Sets the entity to the given item
     *
     * @param entity The entity
     * @return This
     */
    @Override
    J setEntity(E entity);

    /**
     * Sets the entity to the given item
     *
     * @param entity The entity
     * @return This
     */
    J setEntity(Object entity);

    /**
     * If a dto construct is required (classes that extend the entity as transports)
     *
     * @return Class of type that extends Base Entity
     */
    Class<? extends BaseEntity> getConstruct();

    /**
     * If a dto construct is required (classes that extend the entity as transports)
     *
     * @param construct The construct
     * @return This object
     */
    J construct(Class<? extends BaseEntity> construct);

    /**
     * Returns the currently associated cache name
     *
     * @return The cache name associated
     */
    String getCacheName();

    /**
     * Enables query caching on the given query with the associated name
     *
     * @param cacheName   The name for the given query
     * @param cacheRegion The cache region to use
     * @return Always this object
     */
    J setCacheName(String cacheName, String cacheRegion);

    /**
     * Whether this query is configured to run read-only.
     *
     * @return true when read-only execution is enabled
     */
    boolean isReadOnly();

    /**
     * Marks this query as read-only. Read-only queries skip Hibernate dirty-state snapshots and
     * pre-query auto-flush, lowering CPU/GC for read-heavy paths. Opt-in and additive.
     *
     * @param readOnly true to execute read-only
     * @return This object
     */
    J setReadOnly(boolean readOnly);

    /**
     * Adds an OR group to the filter expressions with the previous where statement
     *
     * @param attribute The attribute to apply
     * @param operator  The operator to apply
     * @param value     The value to use
     * @param <X>       The attribute type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J or(Attribute<X, Y> attribute, Operand operator, Collection<Y> value);

    /**
     * Adds an OR group to the filter expressions with the previous where statement
     *
     * @param attribute The attribute to apply
     * @param operator  The operator to apply
     * @param value     The value to use
     * @param <X>       The attribute type
     * @param <Y>       The attribute field type
     * @param nest      If must nest a new group or not
     * @return This
     */
    <X, Y> J or(Attribute<X, Y> attribute, Operand operator, Collection<Y> value, boolean nest);

    /**
     * Adds an OR group to the filter expressions with the previous where statement
     *
     * @param attribute The attribute to apply
     * @param operator  The operator to apply
     * @param value     The value to use
     * @param <X>       The attribute type
     * @param <Y>       The attribute field type
     * @return This
     */

    // <X, Y> J or(Expression<X> attribute, Operand operator, Collection<Y> value, boolean nest);

    /**
     * Adds an OR group to the filter expressions with the previous where statement
     *
     * @param attribute The attribute to apply
     * @param operator  The operator to apply
     * @param value     The value to use
     * @param <X>       The attribute type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J or(Attribute<X, Y> attribute, Operand operator, Y value);

    /**
     * Adds an OR group to the filter expressions with the previous where statement
     *
     * @param attribute The attribute to apply
     * @param operator  The operator to apply
     * @param value     The value to use
     * @param <X>       The attribute type
     * @param <Y>       The attribute field type
     * @param nest      If must nest a new group or not
     * @return This
     */
    <X, Y> J or(Attribute<X, Y> attribute, Operand operator, Y value, boolean nest);

    /**
     * Adds an OR group to the filter expressions with the previous where statement
     *
     * @param attribute The attribute to apply
     * @param operator  The operator to apply
     * @param value     The value to use
     * @param <X>       The attribute type
     * @param <Y>       The attribute field type
     * @param nest      If must nest a new group or not
     * @return This
     */

    //	<X, Y> J or(Expression<X> attribute, Operand operator, Y value, boolean nest);

    /**
     * Adds an OR group to the filter expressions with the previous where statement
     *
     * @param attribute The attribute to apply
     * @param operator  The operator to apply
     * @param value     The value to use
     * @param <X>       The attribute type
     * @param <Y>       The attribute field type
     * @return This
     */
    <X, Y> J or(Attribute<X, Y> attribute, Operand operator, Y[] value);

    /**
     * Adds an OR group to the filter expressions with the previous where statement
     *
     * @param attribute The attribute to apply
     * @param operator  The operator to apply
     * @param value     The value to use
     * @param <X>       The attribute type
     * @param <Y>       The attribute field type
     * @param nest      To start a new group or not
     * @return This
     */
    <X, Y> J or(Attribute<X, Y> attribute, Operand operator, Y[] value, boolean nest);

    /**
     * Adds an OR group to the filter expressions with the previous where statement
     *
     * @param attribute The attribute to apply
     * @param operator  The operator to apply
     * @param value     The value to use
     * @param <X>       The attribute type
     * @param <Y>       The attribute field type
     * @param nest      To start a new group or not
     * @return This
     */

    // <X, Y> J or(Expression<X> attribute, Operand operator, Y[] value, boolean nest);
}

# Entity Assist Reactive

[![Build](https://github.com/Entity-Assist/EntityAssistReactive/actions/workflows/build.yml/badge.svg)](https://github.com/Entity-Assist/EntityAssist/actions/workflows/build.yml)
[![Maven Central](https://img.shields.io/maven-central/v/com.entityassist/entity-assist-reactive)](https://central.sonatype.com/artifact/com.entityassist/entity-assist-reactive)
[![Maven Snapshot](https://img.shields.io/nexus/s/com.entityassist/entity-assist-reactive?server=https%3A%2F%2Foss.sonatype.org&label=Maven%20Snapshot)](https://oss.sonatype.org/content/repositories/snapshots/com/entityassist/entity-assist-reactive/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue)](https://www.apache.org/licenses/LICENSE-2.0)

![Java 25+](https://img.shields.io/badge/Java-25%2B-green)
![Modular](https://img.shields.io/badge/Modular-JPMS-green)
![Guice 7](https://img.shields.io/badge/Guice-7-green)
![Vert.X 5](https://img.shields.io/badge/Vert.x-5-green)
![Maven 4](https://img.shields.io/badge/Maven-4-green)

<!-- Tech icons row -->
![Hibernate Reactive](https://img.shields.io/badge/Hibernate-Reactive_5.1-59666C?logo=hibernate)
![Mutiny](https://img.shields.io/badge/Mutiny-1.x-0A7)
![Guiced](https://img.shields.io/badge/GuicedEE-Persistence-0A7)

CRTP-first, reactive persistence toolkit for [Guiced](https://github.com/GuicedEE) services.
Provides a fluent entity and query-builder DSL on top of **Vert.x 5**, **Hibernate Reactive 5.1**, and **Mutiny**, with PostgreSQL as the default driver via Vert.x reactive SQL clients.
Domain entities and repositories become expressive, type-safe, and truly non-blocking.

Built on [Hibernate Reactive](https://hibernate.org/reactive/) · [Vert.x SQL Client](https://vertx.io/docs/vertx-sql-client/java/) · [Google Guice](https://github.com/google/guice) · [Mutiny](https://smallrye.io/smallrye-mutiny/) · JPMS module `com.entityassist` · Java 25+

## 📦 Installation

This project resolves `com.guicedee:bom:2.7.0` from GitHub Packages with snapshots enabled. To build it, add a
server with ID `packages` to `~/.m2/settings.xml`, using your GitHub username
and a classic personal access token with `read:packages`. In your own
application, use the same ID for the GitHub Packages repository at
`https://maven.pkg.github.com/guicedee/packages`.
[View Guiced Packages](https://github.com/GuicedEE/Packages/packages)

```xml
<dependency>
  <groupId>com.entityassist</groupId>
  <artifactId>entity-assist-reactive</artifactId>
</dependency>
```

<details>
<summary>Gradle (Kotlin DSL)</summary>

```kotlin
implementation("com.entityassist:entity-assist-reactive:2.0.0")
```
</details>

## ✨ Features

- **CRTP-shaped entities** — extend `BaseEntity<J, Q, I>` for self-referencing fluent setters and automatic query builder linkage
- **Fluent query builder DSL** — composable `where()`, `or()`, `orderBy()`, `groupBy()`, `join()`, and aggregate projections with full static typing
- **Reactive CRUD with Mutiny** — `persist()`, `update()`, `delete()`, `get()`, `getAll()`, `getCount()` all return `Uni<T>`
- **Dot-notation path filters** — `where("roles.name", Equals, "ADMIN")` resolves relationship paths without explicit `JoinExpression`
- **Pagination and result limiting** — `setFirstResults()` / `setMaxResults()` for offset-based pagination
- **Aggregate projections** — `selectMin()`, `selectMax()`, `selectSum()`, `selectAverage()`, `selectCount()`, `selectCountDistinct()` with optional aliases
- **Join support** — `INNER`, `LEFT`, `RIGHT` joins with on-clause builders and nested join expressions
- **Criteria delete and update** — bulk `delete()` and `truncate()` via JPA Criteria API, with safety guards against unfiltered deletes
- **Stateless session support** — `builder(StatelessSession)` for high-throughput bulk operations
- **Jakarta Bean Validation** — `validateEntity()` returns constraint violations before persistence
- **JPA Attribute Converters** — built-in `LocalDate`, `LocalDateTime`, and `LocalDate↔Timestamp` converters
- **`ActiveFlag` lifecycle enum** — rich status model with ranged query helpers (`getActiveRange()`, `getVisibleRangeAndUp()`, etc.)
- **Cache integration** — `setCacheRegion()` / `setCacheName()` for second-level cache hints on queries
- **JPMS / SPI ready** — fits Guiced bootstrap and lifecycle; ServiceLoader-driven module discovery

## 🚀 Quick Start

```bash
cp .env.example .env   # update DB credentials + toggles
mvn -B clean verify    # compilation + tests (uses Testcontainers)
```

## 📚 Generate Javadocs

```bash
mvn -DskipTests javadoc:javadoc
```

Generated API docs are written to:

`target/reports/apidocs/index.html`

Build and attach the Javadoc JAR during `package`:

```bash
mvn -DskipTests package
```

Generated Javadoc artifact:

`target/entity-assist-reactive-<version>-javadoc.jar`

Run strict Javadoc checks (includes missing-doc validation):

```bash
mvn -DskipTests -Pstrict-javadocs javadoc:javadoc
```

## 📐 Architecture

### Type Hierarchy

```
IRootEntity                      IQueryBuilderRoot
  └─ IDefaultEntity                └─ IDefaultQueryBuilder
      └─ IBaseEntity                   └─ IQueryBuilder
          ↑                                ↑
 RootEntity<J,Q,I>              QueryBuilderRoot<J,E,I>
   └─ DefaultEntity<J,Q,I>       └─ DefaultQueryBuilder<J,E,I>
       └─ BaseEntity<J,Q,I>          └─ QueryBuilder<J,E,I>
           ↑                              ↑
    Your Entity                    Your QueryBuilder
```

Every entity class binds to a matching query builder via CRTP generics — the entity knows its builder type and vice-versa.

### Entity ↔ Builder Flow

```
Entity.builder(session)
  └─ Guice.get(QueryBuilderClass)
      ├─ setSession(session)
      ├─ setEntity(this)
      └─ return builder
          ├─ where / or / join / orderBy / groupBy …
          ├─ select / selectMin / selectMax …
          └─ get() / getAll() / getCount() / delete() / persist() / update()
              └─ Returns Uni<T>
```

### Static Builder Initializer

If you prefer starting from the entity class instead of `new Entity().builder(session)`, use the static entry point:

```java
EA.from(EntityClass.class)
  .withSession(session)
  .withQueryBuilderOptions(qb -> qb
      .where(EntityClass_.name, Operand.Equals, "Alice")
      .setMaxResults(1))
  .get();
```

You still get the concrete query-builder type (`EntityClassQueryBuilder`) with full compile-time safety.

## 🗺️ Module Graph

```
com.entityassist
 ├── com.guicedee.persistence        (DatabaseModule, SessionFactory wiring)
 ├── com.guicedee.client             (IGuiceContext, Guice injection)
 ├── jakarta.persistence             (JPA Criteria API, @Entity, @Table)
 ├── org.hibernate.reactive          (Mutiny.Session / SessionFactory)
 ├── org.hibernate.orm.core          (Hibernate metamodel, CriteriaBuilder)
 ├── io.smallrye.mutiny              (Uni / Multi reactive types)
 ├── io.vertx.sql.client.pg          (Vert.x PostgreSQL reactive driver)
 └── jakarta.xml.bind                (JAXB for XML binding)
```

## 🧱 Defining a CRTP Entity

```java
@Entity
@Accessors(chain = true)
@Table(name = "entity_class")
public class EntityClass
        extends BaseEntity<EntityClass, EntityClass.EntityClassQueryBuilder, String> {

    @Id
    @Column(name = "id", nullable = false)
    @Getter @Setter
    private String id;

    @Column(name = "name")
    @Getter @Setter
    private String name;

    @Column(name = "description")
    @Getter @Setter
    private String description;

    @Override
    public String getId() { return id; }

    @Override
    public EntityClass setId(String id) {
        this.id = id;
        return this;
    }

    public static class EntityClassQueryBuilder
            extends QueryBuilder<EntityClassQueryBuilder, EntityClass, String> {

        @Override
        public boolean isIdGenerated() {
            return false;
        }
    }
}
```

Entities with relationships work the same way:

```java
@Entity
@Accessors(chain = true)
@Table(name = "entity_class_two")
public class EntityClassTwo
        extends BaseEntity<EntityClassTwo, EntityClassTwo.EntityClassTwoQueryBuilder, String> {

    @Id
    @Column(name = "id", nullable = false)
    @Getter @Setter
    private String id;

    @Column(name = "name")
    @Getter @Setter
    private String name;

    @Column(name = "value")
    @Getter @Setter
    private Integer value;

    @ManyToOne
    @JoinColumn(name = "entity_class_id")
    @Getter @Setter
    private EntityClass entityClass;

    @Override
    public String getId() { return id; }

    @Override
    public EntityClassTwo setId(String id) {
        this.id = id;
        return this;
    }

    public static class EntityClassTwoQueryBuilder
            extends QueryBuilder<EntityClassTwoQueryBuilder, EntityClassTwo, String> {

        @Override
        public boolean isIdGenerated() {
            return false;
        }
    }
}
```

## 🔧 Query Builder DSL

### Persist (Create)

```java
sessionFactory.withSession(session ->
    session.withTransaction(tx ->
        entity.builder(session)
              .persist(entity)
    )
).await().indefinitely();
```

### Find by ID

```java
sessionFactory.withSession(session ->
    new EntityClass()
        .builder(session)
        .find("test1")
        .get()                       // Uni<EntityClass>
).await().indefinitely();
```

### Where / Or / OrderBy

```java
sessionFactory.withSession(session -> {
    var qb = new EntityClass().builder(session);
    return qb
        .where(qb.getAttribute("name"), Operand.Like, "A%")
        .or(qb.getAttribute("name"), Operand.Equals, "Bob")
        .orderBy(qb.getAttribute("name"), OrderByType.ASC)
        .setMaxResults(50)
        .getAll();                   // Uni<List<EntityClass>>
});
```

### Dot-Notation Path Filters (Relationship Traversal)

```java
sessionFactory.withSession(session -> {
    var qb = new EntityClassTwo().builder(session);
    return qb
        .where("entityClass.name", Operand.Equals, "Parent Entity")
        .where("value", Operand.GreaterThan, 10)
        .getAll();
});
```

### Pagination

```java
sessionFactory.withSession(session -> {
    var qb = new EntityClass().builder(session);
    return qb
        .where(qb.getAttribute("name"), Operand.Like, "A%")
        .orderBy(qb.getAttribute("name"), OrderByType.ASC)
        .setFirstResults(0)
        .setMaxResults(20)
        .getAll();
});
```

### Optional single-row lookups

Use `getOrNull()` for a find-or-create branch and `getOrNull(String.class)` for an optional scalar projection.
Both use the same filters, pagination, read-only settings and execution hooks as `get()`.
An empty result emits a null item. Query failures propagate to the caller.
Use `find(ids)` for a bound ID collection, including an empty collection.

For a plain mapped JPA entity, `EA.selectById(session, Row.class, Row_.id, id, Row_.value)` builds a typed
single-column selection on the supplied stateless session. Execute it with `getSingleResultOrNull()` for an optional value.

### Statement time

For PostgreSQL current-time filters use the builder's `statementTime` expression.
The database evaluates it at the start of each statement, including repeated executions
inside one transaction. Use the mapped Java time type for the compared columns.

```java
var now = query.statementTime(OffsetDateTime.class);
return query.where("validFrom", Operand.LessThanEqualTo, now)
        .where("validUntil", Operand.GreaterThan, now)
        .exists();
```

### Recursive membership on a related column

Use `withRecursiveMembership(name, target, anchor, recursiveProducer)` when the
recursive set contains values for a path such as `grant.securityTokenID.id`.
The anchor selects one aliased column. The recursive producer joins the CTE
through that alias and selects the next value of the same type. The builder
uses `UNION DISTINCT` and applies `target IN (SELECT ... FROM ...)`. Project
only the node ID so revisiting a node in a cycle produces a duplicate. Call
`exists()` for a boolean result or select the desired columns on the outer query.

### Automatic selection plan reuse

Stateless `getAll()` calls reuse parameterized criteria for matching entity,
scalar and multi-column selections. Supported predicates include string-path
equality with UUID, String, Long, Integer or Boolean values, statement-time
bounds and fixed restrictions registered by a builder subclass. Each execution
binds its own values and applies pagination. No results are cached.

Association joins, group keys, aggregate operations, projection order, aliases,
sort direction and null precedence contribute to the cache key. Use the builder's
`function` method to retain the function name, return type and ordered arguments.
For example, a classification builder can group by a joined concept name while
enforcing the caller's read permissions.

```java
var rows = new ClassificationQueryBuilder(session).inDateRange().canRead(system, credential);
var concept = rows.getRoot().join("concept", JoinType.LEFT);
var label = rows.function("lower", String.class, concept.get("name"));
return rows.selectColumn(label).selectCount(rows.getRoot().get("id"))
        .groupBy(label).orderBy(label, OrderByType.ASC)
        .getAll(Object[].class);
```

Functions can nest over mapped paths and other recorded expressions. Use trusted
function names. Opaque Criteria expressions, untracked literal arguments, custom
ON clauses, nested builder executors, fetch joins, HAVING clauses and DTO
constructors fall back to fresh criteria. Attribute sorts precede expression sorts.

EntityAssist keeps up to 64 weak plan entries per thread and checks the session
factory on every lookup. `wasPlanReused()` reports a hit on the last list call.
Use `withoutPlanReuse()` on a fresh builder for a diagnostic comparison.

Subclasses can use `restrictSelection` to add a mandatory predicate. Assign each
fixed structure its own enum constant and use the supplied parameter prefix for
every dynamic value. Build the predicate against the supplied query and root.
Keep request data in the binding map. These restrictions belong to the whole
selection and cannot be moved to another root or a bulk mutation.

### Derived tables and window functions

Use `Projection.select` for a stateless scalar query whose outer root is a
derived table. Alias every column selected by the inner query. Apply filters
on window results in the outer query.

```java
static void latest(Projection<UUID> p, Boolean descending) {
    var cb = p.cb();
    var query = p.query();
    var ranked = p.from(query, rows -> {
        var event = rows.from(Event.class);
        var timestamp = event.get("occurred");
        rows.multiselect(event.get("id").alias("eventKey"),
                p.rowNumber(new Expression<?>[]{event.get("request")},
                        descending ? cb.desc(timestamp) : cb.asc(timestamp),
                        cb.desc(event.get("id"))).alias("positionInRequest"))
                .where(cb.equal(event.get("tenant"), cb.parameter(UUID.class, "tenant")));
    });
    query.select(ranked.get("eventKey")).where(cb.equal(ranked.get("positionInRequest"), 1L));
}

// Inside the caller's stateless transaction
var read = Projection.select(session, UUID.class, true, EventReader::latest);
return read.setParameter("tenant", tenant).getResultList();
```

Use `maxWhere(value, predicate)` and `countWhere(value, predicate)` for
filtered aggregates. Count a non-null key to count all matching rows.

The builder automatically reuses a noncapturing definition at the same call
site for the same result type and immutable structural argument on the same
factory and thread. Include choices such as sort direction, optional predicates
and parameter count in that argument. Bind all request data on every execution.
Avoid reading mutable state in the definition. Capturing callbacks build fresh
criteria. Plans share the bounded weak cache with ordinary selections and can
be rebuilt after garbage collection. PostgreSQL planning remains independent.

### Matching keys and counting before pagination

`sameAttributes(other, "tenant", "key")` adds a conjunction of matching paths. Use `eitherDirection("source.id", "target.id", first, second)` for a symmetric edge. Both orientations stay grouped. A lookup ending in `exactlyOne()` counts the entire filtered join, including duplicates. Use `exactlyOneMatching` when even an ineligible duplicate must be counted. Use `exists()` for presence alone.

Use `p.countOver(id)` and `p.countWhereOver(id, p.denied(readable))` to report total and denied rows before pagination. Supply a non-null key. False and SQL null both count as denied. Keep those rows in the query. A zero-row result has no window totals.

### Fluent mutations

Use `Mutation.on(session).insertFrom(target, source)` for cross-entity INSERT SELECT. Add `from(targetPath, sourcePath)`, `keep(...)` and `value(...)` then restrict the source with `byId` or `where`. The insert's `query()` owns additional source roots. Use explicit association ID paths. For generated IDs per source row use a database expression. Check the affected count.

Use `insertIfAbsent(entity, values, match)` for a one-row INSERT SELECT WHERE NOT EXISTS. It rejects an empty match. Retain a unique constraint or an appropriate lock for concurrent writers. `update(entity).setExpression(attribute, expression)` accepts SQL expressions such as statement time. Use paths from that update's own target. Mapped INSERT SELECT projections can bypass numeric boolean converters, so verify the stored flags on the target database.

Use `com.entityassist.querybuilder.builders.Mutation.on(session)` with the existing reactive session. Build a fresh statement for each operation. An update or delete requires a filter. Repeated `where`, `require` and `byId` calls accumulate. Keep subqueries and CTEs on the mutation's own `query()`. Use statement time for permission validity and a supplied transition timestamp for business data.

```java
var db = Mutation.on(session);
return db.update("Document").set("status", "ARCHIVED").byId(id)
        .where(row -> row.eq("owner.id", owner).eq("status", "OPEN"))
        .expect(1, () -> new IllegalStateException("Document changed"));
```

Use `insert(entity, row)` or `insertRows(entity, rows)` for mapped columns. All rows need the same nonempty key set. Use explicit dotted association paths such as `owner.id` and typed null literals. A same-entity insert-select uses `copy(entity).keep(...).from(target, source).value(target, value).byId(previous)`. Specify each target once. Choose `execute()` to inspect counts, `expect(n, failure)` for exact cardinality or `requireRows(failure)` for a nonempty result. Propagate failures to roll back the caller's transaction. Never share a mutable statement or cache bound mutation values.

### Entity builders inside projections

Prefer the application's service factory and `entity.builder(session)` for standalone mapped queries. For a root in an existing statement, a concrete builder may expose a constructor taking `Projection<?> projection, AbstractQuery<?> scope` and call `initializeProjection(projection, scope, Entity.class)` on a fresh builder. Retain the normal no-argument constructor. Pass the exact parent query or subquery that owns the root. Build filters once per cached shape with expressions and parameters, never captured session or principal values.

Finish each projection-scoped builder with `asPredicate()` once. It runs the selection hook, incorporates join predicates and materialises mandatory restrictions and CTEs on the owning statement. Only the projection executes. Reject vetoes, empty predicates and selection-only operations. A fresh service builder can call `inProjection(p, scope)` before adding conditions. For a mapped join use `onRow(p, join)` first and attach its predicate with `join.on(...)` when preserving a left join. Never move configured filters from another root. `filterPredicate()` is a raw snapshot and cannot implement permission composition.

Use a noncapturing definition with named parameters for reusable plans. When a restriction carries request values, `Projection.select` binds them to the fresh execution under separate prefixes and skips caching that definition. Never supply actor values through a shape or a static field. Compile with deprecation warnings enabled and prefer list-based conjunctions and `select(cb.array(List.of(...)))` for object arrays where appropriate.

### Window ordering

Inside a projection, `p.order()` starts a fresh list of sort terms. Use
`asc` and `desc` in precedence order. `latestFirst(time, id)` appends the
timestamp and tie-breaker in descending order. It preserves database null
ordering. The query still decides whether tied or malformed values are valid.

```java
var rank = p.order().latestFirst(p.instant(occurred), eventId)
        .rowNumberBy(owner, request);
inner.multiselect(request.alias("request"), rank.alias("positionInRequest"));
```

`rowNumberBy()` with no keys ranks the entire result. Pass the complete
partition key when rows belong to different owners. Filter a window result
outside its derived table. For an ordinary query, use
`query.orderBy(p.order().asc(request).asc(position).orders())`.
The builder accumulates terms. Both terminals take snapshots and require a
nonempty ordering. Start a new builder for each query scope. Include dynamic
ordering and partition choices in the immutable plan shape.

### Fluent projection predicates

Start with `p.where(row)` or `PredicateBuilder.on(cb, row)`. Conditions are
combined with AND. Use `anyOf` for alternatives and `allOf` for a conjunction
inside an alternative. Each group uses the same row. Use named parameters for
request values and include every structural switch in the projection shape.

```java
var actor = p.cb().parameter(UUID.class, "actor");
var visible = p.where(item)
        .eq("enterprise.id", enterprise)
        .anyOf(group -> group
                .eq("owner.id", actor)
                .allOf(shared -> shared.isTrue("published")
                        .require(readable.contains(query, item.get("id")))))
        .gt("expires", p.statementTime(Instant.class))
        .build();
query.where(visible);
```

Paths resolve from the supplied root or join. Use an explicit left join for
optional associations that must preserve the parent row. `eq` and `ne` accept
a path or expression on the left and a value or expression on the right.
Use `isNull` and `isNotNull` for SQL null tests. Ordered comparisons use
`lt`, `le`, `gt` or `ge`. Use `in` for a nonempty set of literals or expressions
and `like` for a pattern expression. Use `require` to include permission sets,
correlated subqueries or other Criteria predicates.

```java
var links = p.rows(query, DocumentLink.class)
        .matching(link -> link.eq("document.id", document.get("id")));
var exact = p.where(document)
        .eq(links.count("id"), 1L)
        .require(links.matching(link -> link.isTrue("enabled")).exists())
        .build();
```

Create a fresh predicate group for each definition. Fluent methods mutate
that group and `build()` produces a snapshot. Empty groups are rejected.
The `ProjectionRows` lookup remains immutable when extended with `matching`.
See `EntityAssistReactiveTest.fluentPredicatesGroupAndRebind`.

### Projection checks and PostgreSQL text values

- `links.exactlyOneMatching("id", (scope, link) -> ...)` counts a non-null key
  across the base lookup and requires an eligible match. Add eligibility in the
  callback so a duplicate with a revoked grant still counts.
- `rows.exists()` uses SQL EXISTS. To use a bounded scalar subquery call
  `rows.exists(ProjectionRows.Probe.SCALAR)`. Compare both plans with real
  predicates. For a fresh, ungrouped Hibernate integer subquery,
  `Probe.test(cb, lookup)` supplies the non-null selection and applies the
  chosen test. It replaces the selection and can set a one-row limit.
- `p.allTrue(condition)` tests PostgreSQL BOOL_AND. It ignores null inputs.
  Use a two-valued condition or handle nulls explicitly when they must deny access.
  `p.uniqueNonNull(row, value)` compares the row count with the distinct value
  count. Supply a non-null row expression and test presence separately.
- `p.instant(text)` converts timestamp text to a PostgreSQL instant.
  `p.instantWhen(predicate, text)` casts only matching rows. Invalid timestamps
  on matching rows still fail. Use `p.statementTime(Instant.class)` for the
  effective-time boundary.
- `p.where(row).eqParameter("name", String.class, "requestedName")` declares a
  named equality parameter. Rebind on each execution.

Use `UuidTextKeys` only for exact canonical UUIDs stored as text. Handle an empty
list before selecting. A single key uses equality. Larger lists share one shape
and one binding through PostgreSQL ANY. The query never casts stored data to UUID.

```java
var shape = UuidTextKeys.forSize(ids.size());
var read = Projection.select(session, String.class, shape, (p, keys) -> {
    var entry = p.query().from(Entry.class);
    var text = entry.<String>get("externalId");
    p.query().select(text).where(keys.contains(p, text, "ids"));
});
shape.bind(read, "ids", ids);
return read.getResultList();
```

### Correlated lookups inside projections

Use `p.rows(scope, Entity.class)` with an outer query or nested subquery.
`where` returns a new lookup. Each terminal creates its own subquery. For example,
a parent must have exactly one link and that link must be readable.

```java
var links = p.rows(query, DocumentLink.class)
        .where(link -> cb.equal(link.get("document").get("id"), document.get("id")));
var valid = cb.and(cb.equal(links.count("id"), 1L),
        links.where((scope, link) -> readable.contains(scope, link.get("id"))).exists());
```

Count a non-null key for exact multiplicity. `notExists()` tests absence.
Nested permission checks use the callback's scope. Build the lookup within the
projection definition and bind the caller's values on each execution. Use
`p.statementTime(Instant.class)` for PostgreSQL statement time and
`p.parameters(UUID.class, "item", size)` for a fixed-size list of named parameters.
Include the positive size in the shape, bind `item0` through `itemN-1` and
handle the empty case before building the projection.

### Statement-scoped permission sets

Inside a `Projection.select` definition, register each permission CTE once.
The callback builds the scoped policy and returns its key. EntityAssist aliases
the projected columns and builds an `IN` subquery in the scope passed to
`contains`. Duplicate matching grants cannot multiply result rows.

```java
var visible = p.permissions("visible_items", UUID.class, grants -> {
    var grant = grants.from(ItemGrant.class);
    grants.where(cb.equal(grant.get("tenant"), tenant),
            cb.equal(grant.get("actor"), actor), cb.isTrue(grant.get("readAllowed")));
    return grant.get("itemId");
});
var items = p.query().from(Item.class);
p.query().select(items.get("id")).where(cb.equal(items.get("tenant"), tenant),
        visible.contains(p.query(), items.get("id")));
```

For a policy shared by several categories, use the following form.

```java
PermissionCte.Grouped<UUID, String> allowed = p.permissionsBy("item_actions", UUID.class, grants -> {
    var grant = grants.from(ItemAction.class);
    grants.where(cb.equal(grant.get("tenant"), tenant), cb.equal(grant.get("actor"), actor));
    return new PermissionCte.Entry<>(grant.get("itemId"), grant.get("action"));
});
var mayRead = allowed.contains(p.query(), items.get("id"), "read");
```

The examples assume tenant and actor are named parameters and item IDs identify
items within a tenant. Include all applicable ownership, role, lifecycle and time
checks in the definition. Use fixed category values and include variable structural
choices in the shape. Keep the handle inside the defining statement. To use it in a
nested query, pass that query as the scope. Plan reuse never stores permission rows.
See `EntityAssistReactiveTest.permissionCtesRebindAndObserveRevocation`.

### Hibernate Reactive execution plans

The optional GuicedEE Hibernate Reactive adapter lets planned stateless
`getAll()` selections and noncapturing `Projection.select` calls reuse the
translated SQL plan. Install the matching GuicedEE services Hibernate Reactive
wrapper before EntityAssist to use this optimization. Earlier providers,
custom sessions and unsupported definitions use normal Criteria execution.
Each call gets a new query and bindings. Do not put session state, request
values or mutable state into an immutable definition.

The Criteria tree is reused per event-loop thread. Hibernate's factory-local
interpretation cache handles a separate execution plan identified by the
original tree and query options. The adapter retains ORM guards for enabled
filters, graphs and multi-valued bindings. Plan eviction or collection of the
Criteria entry can trigger a new translation.

Measure `getQueryPlanCacheHitCount()` on an isolated factory with statistics
enabled. Use `setQueryPlanCacheable(false)` on a fresh selection for the
execution-only baseline. `wasPlanReused()` measures the Criteria layer.
Neither measurement shows PostgreSQL plan reuse. Test changing values and
permissions before comparing warmed timings with statistics disabled.

### Combining two checks

For a fixed policy that requires exactly one row and excludes any row matching a
second predicate, define a reusable check. Both probes use one statement snapshot.

```java
var check = Check.exactlyOneAndNone(
        EntityClass.EntityClassQueryBuilder::new,
        required -> required.whereParameter("name", "wanted"),
        excluded -> excluded.whereParameter("id", "blocked"));
return check.execute(session, query -> query
        .setParameter("wanted", name)
        .setParameter("blocked", blockedId));
```

The builder constructor takes a `Mutiny.QueryProducer` and calls
`initializeSession(session, EntityClass.class)`. Pass either a `Mutiny.Session` or
a `Mutiny.StatelessSession` to `execute`. Use fixed filter-only definitions
with no request-dependent select hooks. Keep all caller values in named parameters,
including tenant IDs. Bind every parameter on every execution. The check can reuse
a weakly held Criteria tree on the same thread and CriteriaBuilder. It creates a
new executable query each time and never stores results. The possible outcomes are
`NOT_UNIQUE` (zero or multiple required rows), `EXCLUDED` and `MATCH`, in that order.
The check projects the exclusion EXISTS expression from the required rows and limits
the result to two Booleans. No row means missing, a second row proves duplication,
and only a single row can yield MATCH or EXCLUDED. Check performance with your workload.

### Existence and count

Use `exists()` for any match. Hibernate generates a scalar `EXISTS` query, so the database can stop at the first match.
Use `existsExactlyOnce()` when duplicates must fail, for example when checking a unique read grant.
It compares `getCount()` with one. Both checks return a `Uni<Boolean>` before pagination.
Use `getCount()` when the caller needs the total. For a grouped query this returns the number of result groups.
The builder can still execute its original projection after these checks.

```java
sessionFactory.withSession(session -> {
    var qb = new EntityClass().builder(session);
    return qb
        .where(qb.getAttribute("name"), Operand.Like, "A%")
        .getCount();                 // Uni<Long>
});
```

### Aggregate Projections

```java
sessionFactory.withSession(session -> {
    var qb = new EntityClassTwo().builder(session);
    return qb
        .selectMax(qb.getAttribute("value"))
        .get(Integer.class);         // Uni<Integer>
});
```

Available aggregates: `selectMin()`, `selectMax()`, `selectSum()`, `selectSumAsDouble()`, `selectSumAsLong()`, `selectAverage()`, `selectCount()`, `selectCountDistinct()`, `selectColumn()`.

### Joins

```java
sessionFactory.withSession(session -> {
    var parent = new EntityClass().builder(session);
    var child = new EntityClassTwo().builder(session);
    return child
        .join(child.getAttribute("entityClass"), parent, JoinType.INNER)
        .where(parent.getAttribute("name"), Operand.Equals, "Parent Entity")
        .getAll();
});
```

### Bulk Delete

```java
sessionFactory.withSession(session ->
    session.withTransaction(tx -> {
        var qb = new EntityClass().builder(session);
        return qb
            .where(qb.getAttribute("name"), Operand.Equals, "obsolete")
            .delete();               // Uni<Integer> — rows affected
    })
);
```

### Entity Delete

```java
sessionFactory.withSession(session ->
    session.withTransaction(tx ->
        entity.builder(session)
              .delete(entity)        // Uni<EntityClass>
    )
);
```

### Update (Merge)

```java
entity.setName("Updated Name");
sessionFactory.withSession(session ->
    session.withTransaction(tx ->
        entity.builder(session)
              .update()              // Uni<EntityClass>
    )
);
```

### Stateless Sessions

For high-throughput bulk operations where managed state tracking is unnecessary:

```java
sessionFactory.withStatelessSession(session ->
    entity.builder(session)           // uses Mutiny.StatelessSession
          .persist(entity)
);
```

## 🔒 Transactions with Mutiny

```java
sessionFactory.withSession(session ->
    session.withTransaction(tx ->
        new EntityClass().builder(session)
            .persist(new EntityClass().setId("b1").setName("Bob"))
            .chain(() ->
                new EntityClass().builder(session)
                    .find("b1")
                    .get()
            )
            .invoke(found -> log.info("Created and retrieved: {}", found.getName()))
    )
);
```

## ⚙️ Configuration

### Database Module

Database connections are configured via Guiced `DatabaseModule` subclasses annotated with `@EntityManager`.
See `src/test/java/com/test/EntityAssistReactiveDBModule.java` for a complete template:

```java
@EntityManager(value = "entityAssistReactive", defaultEm = true)
public class EntityAssistReactiveDBModule
        extends DatabaseModule<EntityAssistReactiveDBModule>
        implements IGuiceModule<EntityAssistReactiveDBModule> {

    @Override
    protected String getPersistenceUnitName() {
        return "entityAssistReactive";
    }

    @Override
    protected ConnectionBaseInfo getConnectionBaseInfo(
            PersistenceUnitDescriptor unit, Properties filteredProperties) {
        PostgresConnectionBaseInfo connectionInfo = new PostgresConnectionBaseInfo();
        connectionInfo.setServerName("localhost");
        connectionInfo.setPort("5432");
        connectionInfo.setDatabaseName("mydb");
        connectionInfo.setUsername(System.getenv("DB_USER"));
        connectionInfo.setPassword(System.getenv("DB_PASSWORD"));
        connectionInfo.setDefaultConnection(true);
        connectionInfo.setReactive(true);
        return connectionInfo;
    }

    @Override
    protected String getJndiMapping() {
        return "jdbc:entityAssistReactive";
    }
}
```

### JPMS Registration

```java
module my.app {
    requires com.entityassist;
    requires com.guicedee.persistence;

    opens my.app.entities to org.hibernate.orm.core, com.google.guice, com.entityassist;

    provides com.guicedee.client.services.lifecycle.IGuiceModule
        with my.app.MyDatabaseModule;
}
```

### Environment Variables

Copy `.env.example` to `.env` for local development. Keep secrets out of version control.

| Variable | Purpose | Default |
|---|---|---|
| `DB_HOST` | Database hostname | `localhost` |
| `DB_PORT` | Database port | `5432` |
| `DB_NAME` | Database name | — |
| `DB_USER` | Database username | — |
| `DB_PASSWORD` | Database password | — |
| `ENVIRONMENT` | Runtime environment | `dev` |
| `PORT` | Application port | `8080` |
| `TRACING_ENABLED` | Enable distributed tracing | `false` |
| `ENABLE_DEBUG_LOGS` | Enable debug logging | `false` |
| `TEST_DB_CONTAINER_IMAGE` | Testcontainers Postgres image | `postgres:latest` |
| `SKIP_INTEGRATION_TESTS` | Skip integration tests | `true` |

CI secrets (`SONA_USERNAME`, `SONA_PASSWORD`, `GPG_PRIVATE_KEY`, `GPG_PASSPHRASE`, `GITHUB_ACTOR`, `GITHUB_TOKEN`) are managed via GitHub Actions repository/environment secrets.

## 🧪 Testing (Testcontainers)

The test module uses Testcontainers to spin up a PostgreSQL instance automatically:

```java
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class EntityAssistReactiveTest {

    private Mutiny.SessionFactory sessionFactory;

    @BeforeAll
    public void setup() {
        IGuiceContext.instance();
        JtaPersistService ps = (JtaPersistService) IGuiceContext.get(
            Key.get(PersistService.class, Names.named("entityAssistReactive")));
        ps.start();

        sessionFactory = IGuiceContext.get(
            Key.get(Mutiny.SessionFactory.class, Names.named("entityAssistReactive")));
    }

    @AfterAll
    public void teardown() {
        JtaPersistService ps = (JtaPersistService) IGuiceContext.get(
            Key.get(PersistService.class, Names.named("entityAssistReactive")));
        ps.stop();
    }

    @Test
    void roundTrip() {
        EntityClass entity = new EntityClass()
            .setId("test1")
            .setName("Test Entity")
            .setDescription("Round-trip test");

        sessionFactory.withSession(session ->
            session.withTransaction(tx ->
                entity.builder(session).persist(entity)
            ).chain(() ->
                new EntityClass().builder(session)
                    .find("test1").get()
            ).invoke(found -> {
                assertNotNull(found);
                assertEquals("test1", found.getId());
            })
        ).await().indefinitely();
    }
}
```

The `EntityAssistReactiveDBModule` test module starts the container and wires connection info via `PostgresConnectionBaseInfo`:

```java
@EntityManager(value = "entityAssistReactive", defaultEm = true)
public class EntityAssistReactiveDBModule extends DatabaseModule<EntityAssistReactiveDBModule>
        implements IGuiceModule<EntityAssistReactiveDBModule> {

    private static final PostgreSQLContainer<?> postgresContainer =
        new PostgreSQLContainer<>("postgres:latest")
            .withDatabaseName("entityassist_test")
            .withUsername("postgres")
            .withPassword("postgres");

    static { postgresContainer.start(); }

    // ... getConnectionBaseInfo() reads host/port/credentials from the container
}
```

Register the test module via JPMS `provides` in the test `module-info.java`:

```java
module entity.assist.test {
    requires com.entityassist;
    requires com.guicedee.persistence;
    requires org.junit.jupiter.api;
    requires org.testcontainers;

    opens com.test to org.junit.platform.commons, org.hibernate.orm.core,
                       com.google.guice, net.bytebuddy, com.entityassist;

    provides IGuiceModule with com.test.EntityAssistReactiveDBModule;
}
```

## 🔌 SPI Contracts & Key Classes

### Entities

| Class / Interface | Purpose |
|---|---|
| `RootEntity<J,Q,I>` | Root CRTP entity — `builder()`, `persist()`, `update()`, `validateEntity()`, property map |
| `DefaultEntity<J,Q,I>` | Intermediate layer between Root and Base (extension point) |
| `BaseEntity<J,Q,I>` | Primary superclass for user entities; wires JSON auto-detect and builder linkage |
| `IRootEntity` / `IDefaultEntity` / `IBaseEntity` | SPI interfaces for the entity hierarchy |

### Query Builders

| Class / Interface | Purpose |
|---|---|
| `QueryBuilderRoot<J,E,I>` | Root builder — CriteriaBuilder, session management, `persist()`, `update()`, `getAttribute()` |
| `DefaultQueryBuilder<J,E,I>` | Fluent DSL — `where()`, `or()`, `join()`, `orderBy()`, `groupBy()`, selects, aggregates, `find()`, `in()`, `reset()` |
| `QueryBuilder<J,E,I>` | Primary superclass for user builders — `get()`, `getAll()`, `getCount()`, `delete()`, `truncate()`, `getResultStream()`, cache support |
| `IQueryBuilderRoot` / `IDefaultQueryBuilder` / `IQueryBuilder` | SPI interfaces for the builder hierarchy |

### Enumerations

| Enum | Values |
|---|---|
| `Operand` | `Like`, `NotLike`, `Equals`, `NotEquals`, `Null`, `NotNull`, `LessThan`, `LessThanEqualTo`, `GreaterThan`, `GreaterThanEqualTo`, `InList`, `NotInList` |
| `OrderByType` | `ASC`, `DESC` |
| `SelectAggregrate` | `None`, `Min`, `Max`, `Count`, `CountDistinct`, `Sum`, `SumLong`, `SumDouble`, `Avg` |
| `GroupedFilterType` | `And`, `Or` |
| `ActiveFlag` | `Unknown` → `Deleted` → `Active` → `Permanent` (with ranged helpers like `getActiveRange()`, `getVisibleRangeAndUp()`) |

### Expression Builders

| Class | Purpose |
|---|---|
| `WhereExpression` | Resolves a single `where` predicate from attribute + operand + value |
| `GroupedExpression` | Groups `where` / `or` predicates with AND / OR logic |
| `JoinExpression` | Defines a join: attribute, type, optional on-clause builder, optional executor builder |
| `SelectExpression` | Column selection with optional aggregate function and alias |
| `OrderByExpression` | Column + direction for ORDER BY |
| `GroupByExpression` | Column for GROUP BY |

### Converters

| Converter | Mapping |
|---|---|
| `LocalDateAttributeConverter` | `LocalDate` ↔ `java.sql.Date` |
| `LocalDateTimeAttributeConverter` | `LocalDateTime` ↔ `java.sql.Timestamp` |
| `LocalDateTimestampAttributeConverter` | `LocalDate` ↔ `java.sql.Timestamp` |

`LocalDateTimestampAttributeConverter` writes a date at local midnight and reads the date portion of a timestamp. It preserves null in both directions.

The EntityAssist jar registers the public no-argument constructor of each converter for native images. Hibernate can load converters named in a persistence unit when it builds the session factory.

### Exceptions

| Exception | When |
|---|---|
| `EntityAssistException` | Builder instantiation failure, general entity errors |
| `QueryBuilderException` | Query construction errors |

## 🧰 Troubleshooting & Best Practices

- Always run in a Vert.x context (event loop or worker) when interacting with reactive drivers
- Prefer projections (`selectColumn`, `selectMax`, etc.) for read-heavy paths to reduce entity materialization costs
- Use `setFirstResults()` / `setMaxResults()` for pagination; avoid unbounded loads
- Keep transactions short; chain `Uni` calls and reuse a single session within `withTransaction`
- Bulk `delete()` requires at least one filter — call `truncate()` explicitly if you intend to remove all rows
- Use `Mutiny.StatelessSession` via `builder(statelessSession)` for bulk inserts where change tracking is unnecessary
- Revisit diagrams in `docs/architecture/` when changing relationships or loading strategies

## 🧭 Documentation Home

- Architecture — [`docs/architecture/README.md`](docs/architecture/README.md) indexes the C4/sequence/ERD diagrams
- Prompt Reference — [`docs/PROMPT_REFERENCE.md`](docs/PROMPT_REFERENCE.md)

## 🤝 Contributing

Issues and pull requests are welcome.

- All pull requests should include documentation updates when behavior changes

## 📄 License

[Apache 2.0](https://www.apache.org/licenses/LICENSE-2.0)

### Test bootstrap

Both Guice test fixtures register their named JPMS module before requesting
the context, so either fixture can run first. Run Maven 4.0.0-rc-7 or newer
with JDK 25 and Docker using `mvn verify`. Local verification on 30 December 2026 freshly recompiled and packaged the module with JDK 25 and passed all 31 tests (25 reactive PostgreSQL tests, 3 initialization checks and 3 converter checks, no skips or failures). Reproduce offline with `mvn -o -nsu -Dfmt.skip=true -DlastModGranularityMs=-2147483647 package` using the existing dependencies and disposable PostgreSQL Testcontainers fixture. This does not publish artifacts.

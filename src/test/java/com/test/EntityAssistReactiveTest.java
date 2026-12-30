package com.test;

import com.google.inject.Key;
import com.google.inject.name.Names;
import com.guicedee.client.IGuiceContext;
import com.guicedee.persistence.PersistService;
import com.guicedee.persistence.bind.JtaPersistService;
import com.entityassist.EA;
import com.entityassist.querybuilder.PermissionCte;
import com.entityassist.querybuilder.Projection;
import com.entityassist.querybuilder.ProjectionRows;
import com.entityassist.querybuilder.UuidTextKeys;
import com.entityassist.querybuilder.builders.Check;
import com.entityassist.querybuilder.builders.Mutation;
import java.util.Map;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.entityassist.enumerations.Operand;
import com.entityassist.enumerations.OrderByType;
import io.smallrye.mutiny.Uni;
import lombok.extern.log4j.Log4j2;
import org.hibernate.reactive.mutiny.Mutiny;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Log4j2
public class EntityAssistReactiveTest {
    private Mutiny.SessionFactory sessionFactory;

    @BeforeAll
    public void setup() {
        // Initialize the Guice context
        IGuiceContext.registerModule(EntityAssistReactiveTest.class);
        IGuiceContext.instance();
        log.info("Attempting to get PersistService from Guice");
        JtaPersistService ps = (JtaPersistService)
                IGuiceContext.get(Key.get(PersistService.class, Names.named("entityAssistReactive")));
        assertNotNull(ps, "PersistService should not be null");
        ps.start();

        // Get the session factory
        sessionFactory = IGuiceContext.get(Key.get(Mutiny.SessionFactory.class, Names.named("entityAssistReactive")));
        assertNotNull(sessionFactory, "SessionFactory should not be null");
    }

    @AfterAll
    public void afterAll() {
        JtaPersistService ps = (JtaPersistService)
                IGuiceContext.get(Key.get(PersistService.class, Names.named("entityAssistReactive")));
        ps.stop();
    }

    private static final java.util.concurrent.atomic.AtomicInteger compilations = new java.util.concurrent.atomic.AtomicInteger();

    private static void ranked(Projection<String> projection, Boolean reverse) {
        compilations.incrementAndGet();
        var cb = projection.cb();
        var query = projection.query();
        var derived = projection.from(query, inner -> {
            var entity = inner.from(EntityClass.class);
            var name = entity.<String>get("name");
            var group = entity.get("description");
            inner.multiselect(name.alias("label"), projection.rowNumber(
                    new jakarta.persistence.criteria.Expression<?>[]{group},
                    reverse ? cb.desc(name) : cb.asc(name)).alias("ordinalValue"))
                    .where(cb.equal(group, cb.parameter(String.class, "category")));
        });
        query.select(derived.get("label")).where(cb.equal(derived.get("ordinalValue"), 1L));
    }

    @Test
    void scopedBuilderContributesToParentAndSubquery() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            java.util.function.Function<String, Uni<List<String>>> read = name ->
                    Projection.select(session, String.class, "scoped", (p, shape) -> {
                        var outer = new EntityClass.EntityClassQueryBuilder(p, p.query());
                        assertThrows(IllegalStateException.class, outer::filterPredicate);
                        var sub = p.query().subquery(Integer.class);
                        var inner = new EntityClass.EntityClassQueryBuilder(p, sub);
                        inner.whereParameter("name", "name");
                        inner.where("description", Operand.Equals, outer.getRoot().get("id"));
                        sub.select(p.cb().literal(1)).where(inner.asPredicate());
                        outer.where("name", Operand.Equals, "parent");
                        p.query().select(outer.getRoot().get("id")).where(outer.asPredicate(), p.cb().exists(sub));
                    }).setParameter("name", name).getResultList();
            return session.insertAll(new EntityClass().setId("scope1").setName("parent"),
                            new EntityClass().setId("scope2").setName("child").setDescription("scope1"))
                    .chain(() -> read.apply("child")).invoke(rows -> assertEquals(List.of("scope1"), rows))
                    .chain(() -> read.apply("missing")).invoke(rows -> assertTrue(rows.isEmpty())).replaceWithVoid();
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    private enum Scope { NAME }

    private static final class ScopedFilter extends EntityClass.EntityClassQueryBuilder {
        int calls;
        boolean reject;

        ScopedFilter(Projection<?> owner) {
            super(owner, owner.query());
        }

        ScopedFilter(Mutiny.StatelessSession session) {
            super(session);
        }

        @Override
        public boolean onSelect() {
            calls++;
            where("description", Operand.Equals, "visible");
            return !reject;
        }

        void allow(String name) {
            restrictSelection(Scope.NAME, Map.of("allowed", name), (main, row, prefix) ->
                    getCriteriaBuilder().equal(row.get("name"),
                            getCriteriaBuilder().parameter(String.class, prefix + "allowed")));
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger permissionCompilations =
            new java.util.concurrent.atomic.AtomicInteger();

    @Test
    void boundPermissionsNeverEnterDetachedPlanCache() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            permissionCompilations.set(0);
            java.util.function.Supplier<Uni<List<String>>> read = () ->
                    Projection.select(session, String.class, "bound-permissions", (p, shape) -> {
                        // Deliberately noncapturing. Permission values must force a fresh definition.
                        var filter = new ScopedFilter(p);
                        filter.allow(permissionCompilations.incrementAndGet() == 1 ? "first" : "revoked");
                        p.query().select(filter.getRoot().get("id")).where(filter.asPredicate());
                    }).getResultList();
            return session.insert(new EntityClass().setId("bound1").setName("first").setDescription("visible"))
                    .chain(read::get).invoke(rows -> assertEquals(List.of("bound1"), rows))
                    .chain(read::get).invoke(rows -> assertTrue(rows.isEmpty()))
                    .invoke(() -> assertEquals(2, permissionCompilations.get())).replaceWithVoid();
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void composedPredicatesApplyHooksAndSeparateBindings() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            java.util.function.Function<String, Uni<List<String>>> read = name ->
                    Projection.select(session, String.class, "permissions", (p, shape) -> {
                        var first = new ScopedFilter(session);
                        first.inProjection(p, p.query());
                        first.allow(name);
                        var second = new ScopedFilter(session);
                        second.onRow(p, first.getRoot());
                        second.allow("allowed");
                        p.query().select(first.getRoot().get("id")).where(first.asPredicate(), second.asPredicate());
                        assertEquals(1, first.calls);
                        assertThrows(IllegalStateException.class, first::asPredicate);
                        var rejected = new ScopedFilter(session);
                        rejected.onRow(p, first.getRoot());
                        rejected.reject = true;
                        assertThrows(IllegalStateException.class, rejected::asPredicate);
                        var configured = new ScopedFilter(session);
                        configured.where("name", Operand.Equals, "lost");
                        assertThrows(IllegalStateException.class, () -> configured.inProjection(p, p.query()));
                    }).getResultList();
            return session.insertAll(new EntityClass().setId("permit1").setName("allowed").setDescription("visible"),
                            new EntityClass().setId("permit2").setName("allowed").setDescription("hidden"))
                    .chain(() -> read.apply("allowed")).invoke(rows -> assertEquals(List.of("permit1"), rows))
                    .chain(() -> read.apply("other")).invoke(rows -> assertTrue(rows.isEmpty())).replaceWithVoid();
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void conditionalInsertAndExpressionUpdateUseTheCallerTransaction() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            var db = Mutation.on(session);
            var values = Map.of("id", "conditional", "name", "before");
            assertThrows(IllegalStateException.class, () -> db.insertIfAbsent("EntityClass", values, row -> {}));
            return db.insertIfAbsent("EntityClass", values, row -> row.eq("id", "conditional"))
                    .expect(1, IllegalStateException::new)
                    .chain(() -> db.insertIfAbsent("EntityClass", values, row -> row.eq("id", "conditional"))
                            .expect(0, IllegalStateException::new))
                    .chain(() -> {
                        var change = db.update("EntityClass").byId("conditional");
                        return change.setExpression("name", db.cb().upper(change.query().getTarget().get("name")))
                                .expect(1, IllegalStateException::new);
                    })
                    .chain(() -> db.delete("EntityClass").where(row -> row.eq("id", "conditional").eq("name", "BEFORE"))
                            .expect(1, IllegalStateException::new));
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void guardedMutationsPreserveColumnsAndScope() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            var db = Mutation.on(session);
            String entity = "EntityClass";
            assertThrows(IllegalStateException.class, () -> db.delete(entity).execute());
            assertThrows(IllegalStateException.class, () -> db.update(entity).set("name", "bad").execute());
            assertThrows(IllegalStateException.class, () -> db.copy(entity).keep("name").execute());
            assertThrows(IllegalArgumentException.class, () -> db.insertRows(entity,
                    List.of(Map.of("id", "a"), Map.of("id", "b", "name", "extra"))));
            assertThrows(IllegalArgumentException.class, () -> db.copy(entity).keep("id").value("id", "dup"));
            return db.insertRows(entity, List.of(Map.of("id", "mut-a", "name", "a"), Map.of("name", "b", "id", "mut-b")))
                    .expect(2, IllegalStateException::new)
                    .chain(() -> db.update(entity).set("name", "changed").byId("mut-a")
                            .where(row -> row.eq("name", "b")).expect(0, IllegalStateException::new))
                    .chain(() -> db.update(entity).set("name", "changed").byId("mut-a").requireRows(IllegalStateException::new))
                    .chain(() -> db.copy(entity).value("id", "mut-c").keep("name").from("description", "id")
                            .byId("mut-a").expect(1, IllegalStateException::new))
                    .chain(() -> db.delete(entity).byId("mut-c").where(row -> row.eq("name", "changed")
                            .eq("description", "mut-a")).expect(1, IllegalStateException::new))
                    .chain(() -> session.get(EntityClass.class, "mut-b"))
                    .invoke(row -> assertEquals("b", row.getName())).replaceWithVoid();
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void windowTotalsAndCompositeKeysBeforePagination() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            java.util.function.Supplier<Uni<Object[]>> totals = () -> Projection.select(session, Object[].class, "pairs", (p, shape) -> {
                        var query = p.query();
                        var row = query.from(EntityClass.class);
                        var id = row.get("id");
                        var unique = p.rows(query, EntityClass.class)
                                .matching(other -> other.sameAttributes(row, "name", "description")).exactlyOne();
                        var permission = p.cb().<Boolean>selectCase()
                                .when(p.where(row).eq("id", "kp1").build(), p.cb().literal(true))
                                .otherwise(p.cb().nullLiteral(Boolean.class));
                        query.multiselect(p.countOver(id), p.countWhereOver(id, p.denied(permission)))
                                .where(p.where(row).eitherDirection("name", "description", "east", "west")
                                        .require(unique).build());
                    }).setMaxResults(1).getSingleResult();
            return session.insertAll(
                    new EntityClass().setId("kp1").setName("east").setDescription("west"),
                    new EntityClass().setId("kp2").setName("west").setDescription("east"),
                    new EntityClass().setId("kp3").setName("east").setDescription("east"))
                    .chain(totals::get)
                    .invoke(counts -> {
                        assertEquals(2L, counts[0]);
                        assertEquals(1L, counts[1]);
                    })
                    .chain(() -> session.insert(new EntityClass().setId("kp4").setName("west").setDescription("east")))
                    .chain(totals::get)
                    .invoke(counts -> {
                        // The duplicate reverse key invalidates both matches.
                        assertEquals(1L, counts[0]);
                        assertEquals(0L, counts[1]);
                    }).replaceWithVoid();
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    private static void latestByGroup(Projection<String> p, Boolean partitioned) {
        var query = p.query();
        var latest = p.from(query, inner -> {
            var entity = inner.from(EntityClass.class);
            var id = entity.<String>get("id");
            var group = entity.<String>get("description");
            var name = entity.<String>get("name");
            var order = p.order().latestFirst(entity.get("validFrom"), id);
            var rank = partitioned ? order.rowNumberBy(group, name) : order.rowNumberBy();
            inner.multiselect(id.alias("item"), rank.alias("positionInGroup"))
                    .where(group.in("window-east", "window-west"));
        });
        var item = latest.<String>get("item");
        query.select(item).where(p.where(latest).eq("positionInGroup", 1L).build())
                .orderBy(p.order().asc(item).orders());
    }

    @Test
    void windowOrderingPartitionsAndBreaksTies() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            var time = java.time.OffsetDateTime.parse("2026-01-01T00:00:00Z");
            java.util.function.Function<Boolean, Uni<java.util.List<String>>> read = partitioned ->
                    Projection.select(session, String.class, partitioned, EntityAssistReactiveTest::latestByGroup)
                            .getResultList();
            return session.insertAll(new EntityClass().setId("wa").setName("a").setDescription("window-east").setValidFrom(time),
                            new EntityClass().setId("wb").setName("a").setDescription("window-east").setValidFrom(time),
                            new EntityClass().setId("wc").setName("b").setDescription("window-east").setValidFrom(time),
                            new EntityClass().setId("wd").setName("a").setDescription("window-west").setValidFrom(time),
                            new EntityClass().setId("wz").setName("a").setDescription("window-west").setValidFrom(time.minusDays(1)))
                    .chain(() -> read.apply(true)).invoke(ids -> assertEquals(java.util.List.of("wb", "wc", "wd"), ids))
                    .chain(() -> read.apply(false)).invoke(ids -> assertEquals(java.util.List.of("wd"), ids));
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    private static void permitted(Projection<String> p, Boolean write) {
        var cb = p.cb();
        var granted = p.permissions("actor_keys", String.class, grants -> {
            var grant = grants.from(EntityClass.class);
            grants.where(cb.equal(grant.get("description"), cb.parameter(String.class, "actor")));
            return grant.get("name");
        });
        PermissionCte.Grouped<String, String> policy = p.permissionsBy("policy_keys", String.class, rules -> {
            var rule = rules.from(EntityClass.class);
            rules.where(granted.contains(rules, rule.get("name")));
            return new PermissionCte.Entry<>(rule.get("name"), rule.get("description"));
        });
        var target = p.query().from(EntityClass.class);
        var id = target.<String>get("id");
        p.query().select(id).where(policy.contains(p.query(), id, write ? "write" : "read"));
    }

    @Test
    void permissionCtesRebindAndObserveRevocation() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            var read = new EntityClass().setId("rule-r").setName("doc-a").setDescription("read");
            java.util.function.BiFunction<String, Boolean, Uni<java.util.List<String>>> lookup = (actor, write) ->
                    Projection.select(session, String.class, write, EntityAssistReactiveTest::permitted)
                            .setParameter("actor", actor).getResultList();
            return session.insertAll(new EntityClass().setId("doc-a"), new EntityClass().setId("doc-b"),
                            new EntityClass().setId("grant-a").setName("doc-a").setDescription("alice"),
                            new EntityClass().setId("grant-a2").setName("doc-a").setDescription("alice"),
                            new EntityClass().setId("grant-b").setName("doc-b").setDescription("bob"),
                            read, new EntityClass().setId("rule-w").setName("doc-b").setDescription("write"))
                    .chain(() -> lookup.apply("alice", false)).invoke(ids -> assertEquals(java.util.List.of("doc-a"), ids))
                    .chain(() -> lookup.apply("bob", false)).invoke(ids -> assertTrue(ids.isEmpty()))
                    .chain(() -> lookup.apply("bob", true)).invoke(ids -> assertEquals(java.util.List.of("doc-b"), ids))
                    .chain(() -> lookup.apply("unknown", false)).invoke(ids -> assertTrue(ids.isEmpty()))
                    .chain(() -> session.delete(read))
                    .chain(() -> lookup.apply("alice", false)).invoke(ids -> assertTrue(ids.isEmpty()));
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    private static void filteredDocuments(Projection<String> p, Boolean ignored) {
        var cb = p.cb();
        var query = p.query();
        var item = query.from(EntityClass.class);
        var actor = cb.parameter(String.class, "actor");
        var grants = p.rows(query, EntityClass.class)
                .matching(g -> g.eq("name", item.get("id")).eq("description", actor));
        var filter = p.where(item).in("id", "one", "two", "three")
                .like("name", cb.literal("%")).ge("name", cb.literal("a"))
                .anyOf(group -> group
                        .allOf(own -> own.eq("name", actor).isNotNull("description"))
                        .allOf(shared -> shared.eq("description", "shared").require(grants.exists())))
                .ne("description", "disabled");
        query.select(item.get("id")).where(filter.build()).orderBy(cb.asc(item.get("id")));
    }

    @Test
    void fluentPredicatesGroupAndRebind() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            var cb = (org.hibernate.query.criteria.HibernateCriteriaBuilder) session.getFactory().getCriteriaBuilder();
            var row = cb.createQuery(String.class).from(EntityClass.class);
            var empty = com.entityassist.querybuilder.builders.PredicateBuilder.on(cb, row);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, empty::build);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> empty.anyOf(g -> {}));
            org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class, () -> empty.eq("name", null));
            java.util.function.Function<String, Uni<java.util.List<String>>> lookup = actor ->
                    Projection.select(session, String.class, false, EntityAssistReactiveTest::filteredDocuments)
                            .setParameter("actor", actor).getResultList();
            return session.insertAll(new EntityClass().setId("one").setName("alice").setDescription("owned"),
                            new EntityClass().setId("two").setName("bob").setDescription("shared"),
                            new EntityClass().setId("three").setName("alice").setDescription("disabled"),
                            new EntityClass().setId("four").setName("alice").setDescription("owned"),
                            new EntityClass().setId("grant").setName("two").setDescription("alice"))
                    .chain(() -> lookup.apply("alice")).invoke(ids -> assertEquals(java.util.List.of("one", "two"), ids))
                    .chain(() -> lookup.apply("bob")).invoke(ids -> assertEquals(java.util.List.of("two"), ids))
                    .chain(() -> lookup.apply("unknown")).invoke(ids -> assertTrue(ids.isEmpty()));
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    private static void timestamps(Projection<String> p, UuidTextKeys shape) {
        var query = p.query();
        var row = query.from(EntityClass.class);
        var value = row.<String>get("description");
        var clock = p.instantWhen(p.where(row).eqParameter("name", String.class, "kind").build(), value);
        query.select(row.get("id")).where(shape.contains(p, row.get("id"), "keys"),
                p.cb().isNotNull(clock)).orderBy(p.cb().asc(value));
    }

    @Test
    void uuidTextAndConditionalTimeRebind() {
        var first = java.util.UUID.randomUUID();
        var next = java.util.UUID.randomUUID();
        var other = java.util.UUID.randomUUID();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> UuidTextKeys.forSize(0));
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            java.util.function.Function<java.util.List<java.util.UUID>, Uni<java.util.List<String>>> lookup = keys -> {
                var shape = UuidTextKeys.forSize(keys.size());
                var query = Projection.select(session, String.class, shape, EntityAssistReactiveTest::timestamps);
                shape.bind(query, "keys", keys);
                return query.setParameter("kind", "date").getResultList();
            };
            return session.insertAll(new EntityClass().setId(first.toString()).setName("date").setDescription("2026-01-01T00:00:00Z"),
                            new EntityClass().setId(next.toString()).setName("date").setDescription("2026-01-02T00:00:00Z"),
                            new EntityClass().setId(other.toString()).setName("note").setDescription("not a timestamp"),
                            new EntityClass().setId("malformed").setName("date").setDescription("2026-01-03T00:00:00Z"))
                    .chain(() -> lookup.apply(java.util.List.of(first)))
                    .invoke(ids -> assertEquals(java.util.List.of(first.toString()), ids))
                    .chain(() -> lookup.apply(java.util.List.of(next, other, next)))
                    .invoke(ids -> assertEquals(java.util.List.of(next.toString()), ids))
                    .chain(() -> lookup.apply(java.util.List.of(next, first)))
                    .invoke(ids -> assertEquals(java.util.List.of(first.toString(), next.toString()), ids));
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    private static void uniqueGrant(Projection<String> p, Integer size) {
        var cb = p.cb();
        var query = p.query();
        var item = query.from(EntityClass.class);
        var id = item.<String>get("id");
        var grants = p.rows(query, EntityClass.class).where(row -> cb.equal(row.get("name"), id));
        var readable = grants.exactlyOneMatching("id", (scope, row) -> cb.equal(row.get("description"), "read"));
        query.select(id).where(id.in(p.parameters(String.class, "item", size)),
                readable, grants.exists(ProjectionRows.Probe.SCALAR),
                grants.where(row -> cb.equal(row.get("description"), "deny")).notExists(),
                cb.isNotNull(p.statementTime(java.time.Instant.class)));
    }

    @Test
    void projectionRowsPreserveUnfilteredMultiplicityAndOuterKeys() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            var duplicate = new EntityClass().setId("extra").setName("b").setDescription("write");
            java.util.function.Supplier<Uni<java.util.List<String>>> lookup = () ->
                    Projection.select(session, String.class, 2, EntityAssistReactiveTest::uniqueGrant)
                            .setParameter("item0", "a").setParameter("item1", "b").getResultList();
            return session.insertAll(new EntityClass().setId("a"), new EntityClass().setId("b"),
                            new EntityClass().setId("grant1").setName("a").setDescription("read"),
                            new EntityClass().setId("grant2").setName("b").setDescription("read"), duplicate)
                    .chain(lookup::get).invoke(ids -> assertEquals(java.util.List.of("a"), ids))
                    .chain(() -> session.delete(duplicate))
                    .chain(lookup::get).invoke(ids -> assertEquals(java.util.Set.of("a", "b"), java.util.Set.copyOf(ids)));
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void derivedPlansRebindAndSeparateOrdering() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            compilations.set(0);
            var executions = new java.util.ArrayList<Mutiny.SelectionQuery<String>>();
            for (boolean reverse : new boolean[]{false, false, true}) {
                executions.add(Projection.select(session, String.class, reverse, EntityAssistReactiveTest::ranked));
            }
            assertEquals(2, compilations.get());
            return session.insertAll(new EntityClass().setId("window-a").setName("A").setDescription("first"),
                            new EntityClass().setId("window-b").setName("B").setDescription("first"),
                            new EntityClass().setId("window-c").setName("C").setDescription("second"))
                    .chain(() -> executions.get(0).setParameter("category", "first").getSingleResult())
                    .invoke(value -> assertEquals("A", value))
                    .chain(() -> executions.get(1).setParameter("category", "second").getSingleResult())
                    .invoke(value -> assertEquals("C", value))
                    .chain(() -> executions.get(2).setParameter("category", "first").getSingleResult())
                    .invoke(value -> assertEquals("B", value));
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void statelessExecutionPlanRebindsAndHonoursBypass() {
        org.junit.jupiter.api.Assumptions.assumeTrue(Class.forName(Mutiny.class.getModule(),
                "org.hibernate.reactive.query.ReusableSelection") != null, "Optional execution adapter unavailable");
        var stats = sessionFactory.getStatistics();
        boolean enabled = stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        try {
            sessionFactory.withStatelessTransaction((session, tx) -> {
                tx.markForRollback();
                var reads = new java.util.ArrayList<Mutiny.SelectionQuery<String>>();
                for (int i = 0; i < 3; i++) {
                    reads.add(Projection.select(session, String.class, false, EntityAssistReactiveTest::ranked));
                }
                var first = reads.get(0).setParameter("category", "plan-left");
                var second = reads.get(1).setParameter("category", "plan-right");
                var bypass = reads.get(2).setParameter("category", "plan-none").setQueryPlanCacheable(false);
                return session.insertAll(
                                new EntityClass().setId("plan-L").setDescription("plan-left").setName("L"),
                                new EntityClass().setId("plan-R").setDescription("plan-right").setName("R"))
                        .chain(() -> first.getSingleResult())
                        .chain(left -> {
                            assertEquals("L", left);
                            long hits = stats.getQueryPlanCacheHitCount();
                            return second.getSingleResult().chain(right -> {
                                assertEquals("R", right);
                                assertEquals(hits + 1, stats.getQueryPlanCacheHitCount());
                                return bypass.getResultList().invoke(rows -> {
                                    assertTrue(rows.isEmpty());
                                    assertEquals(hits + 1, stats.getQueryPlanCacheHitCount());
                                });
                            });
                        });
            }).await().atMost(java.time.Duration.ofSeconds(30));
        } finally {
            stats.setStatisticsEnabled(enabled);
        }
    }

    @Test
    void structuredSelectionPlans() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            var first = new EntityClass().setId("shape-a").setDescription("x").setName("Alpha");
            var second = new EntityClass().setId("shape-b").setDescription("x").setName("Beta");
            var third = new EntityClass().setId("shape-c").setDescription("x").setName("Alpha");
            var fourth = new EntityClass().setId("shape-d").setDescription("y").setName("Gamma");
            var a = grouped(session, "x", "lower", OrderByType.ASC);
            var b = grouped(session, "y", "lower", OrderByType.ASC);
            var descending = grouped(session, "x", "lower", OrderByType.DESC);
            var upper = grouped(session, "x", "upper", OrderByType.ASC);
            var opaque = new EntityClass().builder(session).where("description", Operand.Equals, "y");
            opaque.selectColumn(opaque.getCriteriaBuilder().upper(opaque.getRoot().get("name")));
            return session.insertAll(first, second, third, fourth)
                    .chain(() -> a.getAll(Object[].class)).invoke(rows -> {
                        assertEquals(2, rows.size());
                        assertEquals("alpha", rows.getFirst()[0]);
                        assertEquals(2L, rows.getFirst()[1]);
                    })
                    .chain(() -> b.getAll(Object[].class)).invoke(rows -> {
                        assertTrue(b.wasPlanReused());
                        assertEquals("gamma", rows.getFirst()[0]);
                        assertEquals(1L, rows.getFirst()[1]);
                    })
                    .chain(() -> descending.getAll(Object[].class))
                    .invoke(rows -> assertEquals("beta", rows.getFirst()[0]))
                    .chain(() -> upper.getAll(Object[].class))
                    .invoke(rows -> assertEquals("ALPHA", rows.getFirst()[0]))
                    .chain(() -> opaque.getAll(String.class)).invoke(rows -> {
                        assertEquals(java.util.List.of("GAMMA"), rows);
                        assertFalse(opaque.wasPlanReused());
                    });
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    private EntityClass.EntityClassQueryBuilder grouped(Mutiny.StatelessSession session, String description,
                                                         String function, OrderByType direction) {
        var rows = new EntityClass().builder(session).where("description", Operand.Equals, description);
        var name = rows.function(function, String.class, rows.getRoot().get("name"));
        return rows.groupBy(EntityClass_.name).orderBy(EntityClass_.name, direction)
                .selectColumn(name).selectCount(EntityClass_.id);
    }

    @Test
    void automaticSelectionPlans() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            tx.markForRollback();
            var first = new EntityClass().setId("auto-a").setName("first");
            var second = new EntityClass().setId("auto-b").setName("second");
            var a = new EntityClass().builder(session).where("name", Operand.Equals, "first");
            var b = new EntityClass().builder(session).where("name", Operand.Equals, "second");
            var byId = new EntityClass().builder(session).where("id", Operand.Equals, "auto-b");
            var projection = new EntityClass().builder(session).where("name", Operand.Equals, "second");
            projection.selectColumn(projection.getRoot().get("id"));
            return session.insertAll(first, second)
                    .chain(() -> a.getAll()).invoke(rows -> assertEquals("auto-a", rows.getFirst().getId()))
                    .chain(() -> b.getAll()).invoke(rows -> {
                        assertTrue(b.wasPlanReused());
                        assertEquals("auto-b", rows.getFirst().getId());
                    })
                    .chain(() -> byId.getAll()).invoke(rows -> assertEquals("second", rows.getFirst().getName()))
                    .chain(() -> projection.getAll(String.class))
                    .invoke(rows -> assertEquals(java.util.List.of("auto-b"), rows));
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void reusableChecksBindEachExecution() {
        var check = Check.exactlyOneAndNone(
                EntityClass.EntityClassQueryBuilder::new,
                required -> required.whereParameter("name", "wanted"),
                excluded -> excluded.whereParameter("id", "blocked"));
        var first = new EntityClass().setId("probe-one").setName("single");
        var other = new EntityClass().setId("probe-two").setName("duplicate");
        var third = new EntityClass().setId("probe-three").setName("duplicate");
        var fourth = new EntityClass().setId("probe-four").setName("duplicate");
        sessionFactory.withStatelessTransaction((session, tx) -> session.insertAll(first, other, third, fourth)
                .chain(() -> check.execute(session, q -> q.setParameter("wanted", "single")
                        .setParameter("blocked", "absent")))
                .invoke(result -> assertEquals(Check.Result.MATCH, result))
                .chain(() -> check.execute(session, q -> q.setParameter("wanted", "single")
                        .setParameter("blocked", "probe-two")))
                .invoke(result -> assertEquals(Check.Result.EXCLUDED, result))
                .chain(() -> check.execute(session, q -> q.setParameter("wanted", "duplicate")
                        .setParameter("blocked", "absent")))
                .invoke(result -> assertEquals(Check.Result.NOT_UNIQUE, result))
                .chain(() -> check.execute(session, q -> q.setParameter("wanted", "duplicate")
                        .setParameter("blocked", "probe-one")))
                .invoke(result -> assertEquals(Check.Result.NOT_UNIQUE, result)))
                .chain(() -> sessionFactory.withStatelessSession(session -> check.execute(session,
                        q -> q.setParameter("wanted", "missing").setParameter("blocked", "absent"))))
                .invoke(result -> assertEquals(Check.Result.NOT_UNIQUE, result))
                .await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void statementTimeAdvancesWithinStatelessTransaction() {
        sessionFactory.withStatelessTransaction((session, tx) -> {
            var query = new EntityClass().builder(session).find("statement-time");
            var now = query.statementTime(java.time.OffsetDateTime.class);
            query.where("validFrom", Operand.LessThanEqualTo, now);
            // Build before inserting. The row starts after transaction_timestamp(), but before the SELECT.
            return session.createNativeQuery("""
                            insert into entity_class (id, valid_from)
                            values ('statement-time', statement_timestamp() + interval '10 milliseconds')
                            """).executeUpdate()
                    .chain(query::exists)
                    .chain(ignored -> session.createNativeQuery(
                            "select 1 from pg_sleep(0.02)", Integer.class).getSingleResult())
                    .chain(query::exists)
                    .invoke(found -> assertTrue(found))
                    .chain(() -> session.createNativeQuery("""
                            update entity_class set valid_from = statement_timestamp() + interval '1 day'
                            where id = 'statement-time'
                            """).executeUpdate())
                    .chain(query::exists)
                    .invoke(found -> assertFalse(found));
        }).await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void readOnlyProjectionSkipsAutoFlushForPendingChanges() {
        var entity = new EntityClass().setId("flush-mode").setName("stored");
        sessionFactory.withTransaction((session, tx) -> session.persist(entity)
                .chain(session::flush)
                .invoke(() -> entity.setName("pending"))
                .chain(() -> projectedName(session, entity.getId(), true))
                .invoke(name -> assertEquals("stored", name))
                .chain(() -> projectedName(session, entity.getId(), false))
                .invoke(name -> assertEquals("pending", name)))
                .await().atMost(java.time.Duration.ofSeconds(30));
    }

    private Uni<String> projectedName(Mutiny.Session session, String id, boolean readOnly) {
        var query = new EntityClass().builder(session).where("id", Operand.Equals, id);
        return query.selectColumn(query.getAttribute("name")).setReadOnly(readOnly).get(String.class);
    }

    @Test
    void existsChecksFilteredRowsBeforePagination() {
        var first = new EntityClass().setId("exists-1").setName("exists-match");
        var second = new EntityClass().setId("exists-2").setName("exists-match");
        sessionFactory.withStatelessTransaction((session, tx) -> session.insertAll(first, second)
                .chain(() -> new EntityClass().builder(session)
                        .where("name", Operand.Equals, "exists-match")
                        .setFirstResults(10)
                        .exists())
                .invoke(found -> assertTrue(found)))
                .chain(() -> sessionFactory.withStatelessSession(session -> {
                    var matches = new EntityClass().builder(session).where("name", Operand.Equals, "exists-match");
                    return matches.exists()
                            .invoke(found -> assertTrue(found))
                            .chain(matches::existsExactlyOnce)
                            .invoke(unique -> assertFalse(unique))
                            .chain(() -> new EntityClass().builder(session).find(first.getId())
                                    .setFirstResults(10).existsExactlyOnce())
                            .invoke(unique -> assertTrue(unique))
                            .chain(() -> new EntityClass().builder(session).find("exists-missing").existsExactlyOnce())
                            .invoke(unique -> assertFalse(unique))
                            .chain(matches::getCount)
                            .invoke(total -> assertEquals(2L, total))
                            .chain(() -> matches.getAll())
                            .invoke(rows -> assertEquals(2, rows.size()))
                            .chain(() -> new EntityClass().builder(session)
                                    .where("name", Operand.Equals, "exists-missing")
                                    .exists())
                            .invoke(found -> assertFalse(found));
                }))
                .await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void optionalLookupsAndIdListsUseTheConfiguredFilters() {
        var saved = new EntityClass().setId("lookup-id").setName("stored name");
        sessionFactory.withStatelessTransaction(session -> session.insert(saved)
                .chain(() -> new EntityClass().builder(session).find(saved.getId()).getOrNull())
                .invoke(row -> assertEquals(saved.getId(), row.getId()))
                .chain(() -> {
                    var query = new EntityClass().builder(session)
                            .find(java.util.List.of(saved.getId(), "missing-id", saved.getId()));
                    return query.selectColumn(query.getAttribute("name")).getOrNull(String.class);
                })
                .invoke(name -> assertEquals("stored name", name))
                .chain(() -> EA.selectById(session, EntityClass.class, EntityClass_.id, saved.getId(), EntityClass_.name)
                        .getSingleResult())
                .invoke(name -> assertEquals("stored name", name))
                .chain(() -> new EntityClass().builder(session).find("missing-id").getOrNull())
                .invoke(row -> assertNull(row))
                .chain(() -> new EntityClass().builder(session).find(java.util.List.<String>of()).exists())
                .invoke(found -> assertFalse(found)))
                .await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    void groupedProjectionKeepsEveryGroupAndHavingPredicate() {
        var a = new EntityClass().setId("group-a").setName("group-one").setDescription("north");
        var b = new EntityClass().setId("group-b").setName("group-one").setDescription("north");
        var c = new EntityClass().setId("group-c").setName("group-one").setDescription("south");
        var d = new EntityClass().setId("group-d").setName("group-two").setDescription("north");
        var e = new EntityClass().setId("group-e").setName("group-two").setDescription("north");
        sessionFactory.withStatelessTransaction(session -> session.insertAll(a, b, c, d, e)
                .chain(() -> {
                    var query = new EntityClass().builder(session)
                            .where("name", Operand.Like, "group-%")
                            .groupBy(EntityClass_.name).groupBy(EntityClass_.description)
                            .selectColumn(EntityClass_.name).selectColumn(EntityClass_.description)
                            .selectCount(EntityClass_.id);
                    var cb = query.getCriteriaBuilder();
                    query.getHavingExpressions().add(cb.gt(cb.count(query.getRoot()), 1L));
                    query.getHavingExpressions().add(cb.equal(query.getRoot().get("name"), "group-one"));
                    return query.getCount()
                            .invoke(groups -> assertEquals(1L, groups))
                            .chain(() -> query.getAll(Object[].class));
                })
                .invoke(rows -> {
                    assertEquals(1, rows.size());
                    org.junit.jupiter.api.Assertions.assertArrayEquals(new Object[]{"group-one", "north", 2L}, rows.getFirst());
                }))
                .await().atMost(java.time.Duration.ofSeconds(30));
    }

    @Test
    public void testEntityClassPersistence() {
        // Create a new entity
        EntityClass entity =
                new EntityClass().setId("test1").setName("Test Entity").setDescription("This is a test entity");

        // Use sessionFactory to start a reactive session and transaction
        sessionFactory
                .withSession(session -> {
                    // Persist the entity
                    return session.withTransaction(tx -> {
                                return entity.builder(session).persist(entity).invoke(persisted -> {
                                    // Verify the entity was persisted
                                    assertNotNull(persisted);
                                    assertEquals("test1", persisted.getId());
                                    assertEquals("Test Entity", persisted.getName());
                                    assertEquals("This is a test entity", persisted.getDescription());
                                });
                            })
                            .chain(() -> {
                                // Find the entity by ID
                                return session.withTransaction(tx -> {
                                    return new EntityClass()
                                            .builder(session)
                                            .find("test1")
                                            .get()
                                            .invoke(foundEntity -> {
                                                // Verify the entity was found
                                                assertNotNull(foundEntity);
                                                assertEquals("test1", foundEntity.getId());
                                                assertEquals("Test Entity", foundEntity.getName());
                                                assertEquals("This is a test entity", foundEntity.getDescription());
                                            });
                                });
                            });
                })
                .await()
                .indefinitely();
    }

    @Test
    public void testEntityClassTwoPersistence() {
        // Create a parent entity
        EntityClass parent =
                new EntityClass().setId("parent1").setName("Parent Entity").setDescription("This is a parent entity");

        // Use sessionFactory to start a reactive session and transaction
        sessionFactory
                .withSession(session -> {
                    // Persist the parent entity
                    return session.withTransaction(tx -> {
                                return parent.builder(session).persist(parent);
                            })
                            .chain(persistedParent -> {
                                // Create a child entity
                                EntityClassTwo child = new EntityClassTwo()
                                        .setId("child1")
                                        .setName("Child Entity")
                                        .setValue(42)
                                        .setEntityClass(persistedParent);

                                // Persist the child entity
                                return session.withTransaction(tx -> {
                                    return child.builder(session).persist(child).invoke(persistedChild -> {
                                        // Verify the child entity was persisted
                                        assertNotNull(persistedChild);
                                        assertEquals("child1", persistedChild.getId());
                                        assertEquals("Child Entity", persistedChild.getName());
                                        assertEquals(42, persistedChild.getValue());
                                        assertNotNull(persistedChild.getEntityClass());
                                        assertEquals(
                                                "parent1",
                                                persistedChild.getEntityClass().getId());
                                    });
                                });
                            });
                })
                .await()
                .indefinitely();
    }

    @Test
    public void testCommonTableExpression() {
        // Seed three rows: two ACTIVE, one INACTIVE
        sessionFactory
                .withSession(session -> session.withTransaction(tx -> new EntityClass()
                                .setId("cte1")
                                .setName("Alpha")
                                .setDescription("ACTIVE")
                                .builder(session)
                                .persist()
                                .chain(() -> new EntityClass()
                                        .setId("cte2")
                                        .setName("Avon")
                                        .setDescription("ACTIVE")
                                        .builder(session)
                                        .persist())
                                .chain(() -> new EntityClass()
                                        .setId("cte3")
                                        .setName("Gamma")
                                        .setDescription("ACTIVE")
                                        .builder(session)
                                        .persist())
                                .chain(() -> new EntityClass()
                                        .setId("cte4")
                                        .setName("Apex")
                                        .setDescription("INACTIVE")
                                        .builder(session)
                                        .persist()))
                        .chain(() -> {
                            // CTE body: only ACTIVE rows
                            var activeOnly =
                                    new EntityClass().builder(session).where("description", Operand.Equals, "ACTIVE");

                            // Outer query reads FROM the CTE and filters names starting with "A"
                            return new EntityClass()
                                    .builder(session)
                                    .with("active_entities", activeOnly)
                                    .where("name", Operand.Like, "A%")
                                    .getAll()
                                    .invoke(results -> {
                                        // Alpha + Avon match (ACTIVE and name A%); Gamma excluded by name; Apex
                                        // excluded by description
                                        assertNotNull(results);
                                        assertEquals(2, results.size());
                                        assertTrue(results.stream()
                                                .allMatch(e -> e.getName().startsWith("A")));
                                        assertTrue(results.stream().allMatch(e -> "ACTIVE".equals(e.getDescription())));
                                    });
                        }))
                .await()
                .indefinitely();
    }

    @Test
    public void testRecursiveHierarchyCommonTableExpression() {
        // Tree:  1 -> 2 -> 3, 1 -> 4   (subtree of 1 = {1,2,3,4})
        // Separate tree: 9 -> 10       (must NOT appear)
        sessionFactory
                .withSession(session -> session.withTransaction(tx -> new CategoryNode()
                                .setId("1")
                                .setName("root")
                                .setParentId(null)
                                .builder(session)
                                .persist()
                                .chain(() -> new CategoryNode()
                                        .setId("2")
                                        .setName("child-of-1")
                                        .setParentId("1")
                                        .builder(session)
                                        .persist())
                                .chain(() -> new CategoryNode()
                                        .setId("3")
                                        .setName("child-of-2")
                                        .setParentId("2")
                                        .builder(session)
                                        .persist())
                                .chain(() -> new CategoryNode()
                                        .setId("4")
                                        .setName("child-of-1")
                                        .setParentId("1")
                                        .builder(session)
                                        .persist())
                                .chain(() -> new CategoryNode()
                                        .setId("9")
                                        .setName("other-root")
                                        .setParentId(null)
                                        .builder(session)
                                        .persist())
                                .chain(() -> new CategoryNode()
                                        .setId("10")
                                        .setName("child-of-9")
                                        .setParentId("9")
                                        .builder(session)
                                        .persist()))
                        .chain(() -> {
                            // Anchor: start at node "1"
                            var anchor = new CategoryNode().builder(session).where("id", Operand.Equals, "1");

                            // Recursively walk children via the parentId self-reference
                            return new CategoryNode()
                                    .builder(session)
                                    .withRecursiveHierarchy("subtree", anchor, "parentId")
                                    .getAll()
                                    .invoke(results -> {
                                        assertNotNull(results);
                                        var ids = results.stream()
                                                .map(CategoryNode::getId)
                                                .sorted()
                                                .toList();
                                        // node 1 and all of its descendants, nothing from the 9/10 tree
                                        assertEquals(java.util.List.of("1", "2", "3", "4"), ids);
                                    });
                        }))
                .await()
                .indefinitely();
    }
}

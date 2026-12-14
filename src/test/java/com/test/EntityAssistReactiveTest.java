package com.test;

import com.google.inject.Key;
import com.google.inject.name.Names;
import com.guicedee.client.IGuiceContext;
import com.guicedee.persistence.PersistService;
import com.guicedee.persistence.bind.JtaPersistService;
import com.entityassist.EA;
import com.entityassist.enumerations.Operand;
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
        sessionFactory.withTransaction((session, tx) -> session.persistAll(first, second)
                .chain(() -> new EntityClass().builder(session)
                        .where("name", Operand.Equals, "exists-match")
                        .setFirstResults(10)
                        .exists())
                .invoke(found -> assertTrue(found)))
                .chain(() -> sessionFactory.withStatelessSession(session -> {
                    var matches = new EntityClass().builder(session).where("name", Operand.Equals, "exists-match");
                    return matches.exists()
                            .invoke(found -> assertTrue(found))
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

package com.entityassist.querybuilder;

import jakarta.persistence.criteria.CriteriaQuery;
import org.hibernate.reactive.mutiny.Mutiny;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Supplier;

/** A bounded per-event-loop cache of detached, parameter-only criteria. */
final class SelectionPlans {
    record Shape(Class<?> builder, Class<?> entity, Class<?> result, String column, SelectionLayout layout,
                 boolean distinct, List<?> comparisons, List<Enum<?>> restrictions) implements Key {}

    sealed interface Key permits Shape, Projection.Shape {}

    private record Entry(Mutiny.SessionFactory owner, CriteriaQuery<?> query) {}

    private static final ThreadLocal<LinkedHashMap<Key, WeakReference<Entry>>> CACHE =
            ThreadLocal.withInitial(LinkedHashMap::new);

    static CriteriaQuery<?> resolve(Mutiny.SessionFactory factory, Key shape, Supplier<CriteriaQuery<?>> compile) {
        return resolve(factory, shape, compile, () -> true);
    }

    static CriteriaQuery<?> resolve(Mutiny.SessionFactory factory, Key shape, Supplier<CriteriaQuery<?>> compile,
            java.util.function.BooleanSupplier cacheable) {
        var plans = CACHE.get();
        var reference = plans.remove(shape);
        var entry = reference == null ? null : reference.get();
        if (entry == null || entry.owner() != factory) {
            entry = new Entry(factory, compile.get());
            if (!cacheable.getAsBoolean()) return entry.query();
        }
        if (plans.size() >= 64) plans.pollFirstEntry();
        plans.put(shape, new WeakReference<>(entry));
        return entry.query();
    }

    // The GuicedEE provider optionally supplies this bridge. Keep upstream Hibernate
    // Reactive and earlier wrapper versions usable without opening provider internals.
    private static final MethodHandle EXECUTOR = executor();

    private static MethodHandle executor() {
        try {
            var provider = Class.forName("org.hibernate.reactive.query.ReusableSelection", false,
                    Mutiny.class.getClassLoader());
            return MethodHandles.publicLookup().findStatic(provider, "create", MethodType.methodType(
                    Mutiny.SelectionQuery.class, Mutiny.StatelessSession.class, CriteriaQuery.class));
        } catch (ReflectiveOperationException | UnsupportedOperationException unavailable) {
            return null;
        }
    }

    static <T> Mutiny.SelectionQuery<T> execute(Mutiny.StatelessSession session, CriteriaQuery<T> criteria) {
        if (EXECUTOR == null) return session.createQuery(criteria);
        try {
            return (Mutiny.SelectionQuery<T>) EXECUTOR.invokeExact(session, criteria);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("Could not create a stateless selection", failure);
        }
    }

    private SelectionPlans() {}
}

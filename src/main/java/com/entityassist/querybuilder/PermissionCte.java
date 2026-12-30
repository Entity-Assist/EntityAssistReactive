package com.entityassist.querybuilder;

import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import org.hibernate.query.criteria.HibernateCriteriaBuilder;
import org.hibernate.query.criteria.JpaCteCriteria;
import org.hibernate.query.criteria.JpaSubQuery;
import org.jspecify.annotations.NonNull;

import java.util.Objects;

/**
 * Membership in a permission set defined by the enclosing projection.
 * Use only within that statement. Each reference builds a fresh subquery
 * in the supplied scope, so duplicate grants never multiply the outer rows.
 */
public final class PermissionCte<K> {
    private final Class<K> keyType;
    private final JpaCteCriteria<Tuple> table;

    PermissionCte(Class<K> keyType, JpaCteCriteria<Tuple> table) {
        this.keyType = keyType;
        this.table = table;
    }

    /** Test a key in the outer query or one of its nested queries. */
    public Predicate contains(AbstractQuery<?> scope, Expression<K> key) {
        var keys = (JpaSubQuery<K>) scope.subquery(keyType);
        var row = keys.from(table);
        keys.select(row.get("permissionKey"));
        return key.in(keys);
    }

    /** Columns projected by a categorized policy. */
    public record Entry<K, C>(@NonNull Expression<K> key, @NonNull Expression<C> category) {}

    /** Category is mandatory so permissions from other categories cannot satisfy the check. */
    public static final class Grouped<K, C> {
        private final HibernateCriteriaBuilder cb;
        private final Class<K> keyType;
        private final JpaCteCriteria<Tuple> table;

        Grouped(HibernateCriteriaBuilder cb, Class<K> keyType, JpaCteCriteria<Tuple> table) {
            this.cb = cb;
            this.keyType = keyType;
            this.table = table;
        }

        /** Use a fixed structural category. Bind request-dependent values inside the policy. */
        public Predicate contains(AbstractQuery<?> scope, Expression<K> key, @NonNull C category) {
            var keys = (JpaSubQuery<K>) scope.subquery(keyType);
            var row = keys.from(table);
            keys.select(row.get("permissionKey")).where(cb.equal(row.get("category"), Objects.requireNonNull(category)));
            return key.in(keys);
        }
    }
}

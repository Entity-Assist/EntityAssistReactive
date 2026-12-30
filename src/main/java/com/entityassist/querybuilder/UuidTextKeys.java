package com.entityassist.querybuilder;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import org.hibernate.reactive.mutiny.Mutiny;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Two projection shapes for exact comparisons with canonical UUID text on PostgreSQL.
 * One parameter suffices for any positive size. Never cast stored text to UUID:
 * malformed and differently formatted values must remain nonmatches.
 */
public enum UuidTextKeys {
    SINGLE, MANY;

    public static UuidTextKeys forSize(int size) {
        if (size < 1) throw new IllegalArgumentException("At least one UUID is required");
        return size == 1 ? SINGLE : MANY;
    }

    public Predicate contains(Projection<?> p, Expression<String> text, String parameter) {
        var cb = p.cb();
        var keys = cb.parameter(String.class, parameter);
        return this == SINGLE ? cb.equal(text, keys)
                : cb.isTrue(cb.sql("? = any(string_to_array(?, ','))", Boolean.class, text, keys));
    }

    /** UUIDs cannot contain the separator. Keep this binding restricted to UUID input. */
    public void bind(Mutiny.SelectionQuery<?> query, String parameter, List<UUID> values) {
        if (forSize(values.size()) != this) throw new IllegalArgumentException("UUID count does not match query shape");
        query.setParameter(parameter, this == SINGLE ? values.getFirst().toString()
                : values.stream().map(UUID::toString).collect(Collectors.joining(",")));
    }
}

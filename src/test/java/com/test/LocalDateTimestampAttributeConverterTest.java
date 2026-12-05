package com.test;

import com.entityassist.converters.LocalDateTimestampAttributeConverter;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LocalDateTimestampAttributeConverterTest {
    private final LocalDateTimestampAttributeConverter converter = new LocalDateTimestampAttributeConverter();

    @Test
    void roundTripsALeapDayThroughMidnight() {
        var leapDay = LocalDate.of(2024, 2, 29);
        var timestamp = converter.convertToDatabaseColumn(leapDay);

        assertEquals(Timestamp.valueOf("2024-02-29 00:00:00"), timestamp);
        assertEquals(leapDay, converter.convertToEntityAttribute(timestamp));
    }

    @Test
    void readsTheDateFromANonMidnightTimestamp() {
        assertEquals(
                LocalDate.of(2024, 2, 29),
                converter.convertToEntityAttribute(Timestamp.valueOf("2024-02-29 23:59:59.999999999")));
    }

    @Test
    void preservesNullInBothDirections() {
        assertNull(converter.convertToDatabaseColumn(null));
        assertNull(converter.convertToEntityAttribute(null));
    }
}

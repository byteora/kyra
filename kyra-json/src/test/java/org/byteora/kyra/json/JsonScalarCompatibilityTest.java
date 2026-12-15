package org.byteora.kyra.json;

import org.byteora.kyra.core.TypeRef;
import org.byteora.kyra.core.annotation.Reflect;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class JsonScalarCompatibilityTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Reflect
    public record JdbcRow(Date day, Time time, Timestamp created) {}

    @Reflect
    public record LegacyDates(java.util.Date day, List<java.util.Date> times) {}

    @Reflect
    public static class Measurements {
        public float ratio;
        public double total;
    }

    @Reflect
    public record Boxed(Float ratio, Double total) {}

    @Reflect
    public static final class Flags {
        public boolean active;
        public Boolean enabled;
    }

    @Test
    void nonzeroNumbersStayTrueEvenWhenTheyUnderflowDouble() {
        assertTrue(mapper.fromJson("1e-400", Boolean.class));
        var flags = mapper.fromJson("{\"active\":-1e-400,\"enabled\":0e-400}", Flags.class);
        assertTrue(flags.active);
        assertFalse(flags.enabled);
        assertArrayEquals(new boolean[]{false, true, true, false},
                mapper.fromJson("[0,1,-1e-400,-0.0]", boolean[].class));
    }

    @Test
    void nonFiniteValuesFailInsteadOfTurningIntoJsonStrings() {
        Measurements invalidFloat = new Measurements();
        invalidFloat.ratio = Float.NaN;
        Measurements invalidDouble = new Measurements();
        invalidDouble.total = Double.NEGATIVE_INFINITY;
        for (Object value : List.of(Double.NaN, Float.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                new float[]{1, Float.NaN}, new double[]{0, Double.POSITIVE_INFINITY},
                invalidFloat, invalidDouble, new Boxed(0f, Double.NaN), new Boxed(Float.NaN, 1d),
                List.of(1d, Double.NaN), Map.of("x", Float.NEGATIVE_INFINITY))) {
            assertThrows(JsonException.class, () -> mapper.toJson(value));
            assertThrows(JsonException.class, () -> mapper.toBytes(value));
            assertThrows(JsonException.class, () -> mapper.writeTo(OutputStream.nullOutputStream(), value));
        }
        assertEquals("[0.1,0.2]", mapper.toJson(new float[]{0.1f, 0.2f}));
        assertEquals("\"NaN\"", mapper.toJson("NaN"));
    }

    @Test
    void legacyDateFieldsRecoverSqlSubtypesFromTheirWireFormats() {
        var time = new Time(Time.valueOf("12:34:56").getTime() + 789);
        var input = new LegacyDates(Date.valueOf("2026-12-14"), List.of(time, Time.valueOf("00:00:00")));
        var output = mapper.fromBytes(mapper.toBytes(input), LegacyDates.class);
        assertEquals(input, output);
        assertInstanceOf(Date.class, output.day());
        assertInstanceOf(Time.class, output.times().getFirst());
        assertEquals(mapper.toJson(input), mapper.toJson(output));
        assertThrows(JsonException.class, () -> mapper.fromJson("\"2026-02-30\"", java.util.Date.class));
        assertThrows(JsonException.class, () -> mapper.fromJson("\"25:00:00\"", java.util.Date.class));
    }

    @Test
    void legacyDateSlotsPreserveSubmillisecondInstantsAndRejectTimestampOverflow() {
        var beforeEpoch = Timestamp.from(Instant.parse("1969-12-31T23:59:59.999999999Z"));
        var recent = Timestamp.from(Instant.parse("2026-12-14T03:10:00.123456789Z"));
        var input = new LegacyDates(beforeEpoch, List.of(recent));
        var result = mapper.fromBytes(mapper.toBytes(input), LegacyDates.class);
        assertEquals(input, result);
        assertEquals(mapper.toJson(input), mapper.toJson(result));
        assertEquals(java.util.Date.class, mapper.fromJson("\"2026-12-14T03:10:00.123Z\"", java.util.Date.class).getClass());
        for (Class<?> target : List.of(java.util.Date.class, Timestamp.class)) {
            assertThrows(JsonException.class, () -> mapper.fromJson("\"+500000000-01-01T00:00:00.000000001Z\"", target));
        }
        Instant limit = Instant.ofEpochMilli(Long.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, mapper.fromJson(mapper.toJson(limit), Timestamp.class).getTime());
        assertThrows(JsonException.class, () -> mapper.fromJson(mapper.toJson(limit.plusMillis(1)), Timestamp.class));
    }

    @Test
    void customNumbersMustProvideOneValidJsonNumber() {
        for (String invalid : List.of("+1", "01", ".5", "1.", "1e", " 1", "1,2", "null", "abc")) {
            Number number = new LiteralNumber(invalid);
            assertThrows(JsonException.class, () -> mapper.toJson(number), invalid);
            assertThrows(JsonException.class, () -> mapper.toBytes(List.of(number)), invalid);
            assertThrows(JsonException.class, () -> mapper.writeTo(OutputStream.nullOutputStream(), Map.of("n", number)), invalid);
        }
        for (String valid : List.of("0", "-0", "-0.123E+45", "2e-10", "12345678901234567890123456789")) {
            assertEquals(valid, mapper.toJson(new LiteralNumber(valid)));
        }
    }

    private static final class LiteralNumber extends Number {
        private final String text;
        LiteralNumber(String text) { this.text = text; }
        @Override public String toString() { return text; }
        @Override public int intValue() { return 0; }
        @Override public long longValue() { return 0; }
        @Override public float floatValue() { return 0; }
        @Override public double doubleValue() { return 0; }
    }

    @Test
    void jdbcTimeKeepsMillisecondsIncludingLeadingZeros() {
        for (String text : List.of("12:34:56.789", "00:00:00.001", "23:59:59.120")) {
            Time time = new Time(Time.valueOf(text.substring(0, 8)).getTime() + Integer.parseInt(text.substring(9)));
            assertEquals("\"" + text + "\"", mapper.toJson(time));
            assertEquals(time, mapper.fromBytes(mapper.toBytes(time), Time.class));
            assertEquals(List.of(time), mapper.fromJson(mapper.toJson(List.of(time)), new TypeRef<List<Time>>() {}));
        }
        assertThrows(JsonException.class, () -> mapper.fromJson("\"12:34:56.0001\"", Time.class));
    }

    @Test
    void floatingPointOverflowIsRejectedInScalarAndFastPaths() {
        for (String input : List.of("1e310", "\"-1e310\"", "9".repeat(310))) {
            assertThrows(JsonException.class, () -> mapper.fromJson(input, Double.class));
            assertThrows(JsonException.class, () -> mapper.fromJson(input, float.class));
            JsonException error = assertThrows(JsonException.class, () -> mapper.fromJson("[0," + input + "]", double[].class));
            assertTrue(error.getMessage().contains("[1]"), error::getMessage);
            assertTrue(error.getMessage().contains("out of range"), error::getMessage);
        }
        assertThrows(JsonException.class, () -> mapper.fromJson("[1e60]", float[].class));
        assertThrows(JsonException.class, () -> mapper.fromJson("[1e60]", new TypeRef<List<Float>>() {}));
        for (String field : List.of("ratio", "total")) {
            String json = "{\"" + field + "\":" + (field.equals("ratio") ? "1e60" : "1e310") + "}";
            JsonException error = assertThrows(JsonException.class, () -> mapper.fromJson(json, Measurements.class));
            assertTrue(error.getMessage().contains("." + field), error::getMessage);
        }
        assertEquals(Float.MAX_VALUE, mapper.fromJson(Float.toString(Float.MAX_VALUE), float.class));
        assertEquals(Double.MAX_VALUE, mapper.fromJson(Double.toString(Double.MAX_VALUE), Double.class));
        assertEquals(new BigDecimal("1e310"), mapper.fromJson("1e310", Number.class));
    }

    @Test
    void jdbcValuesPreserveLocalDateTimeAndInstantPrecision() {
        var row = new JdbcRow(Date.valueOf("2026-12-14"), Time.valueOf("12:10:00"),
                Timestamp.from(Instant.parse("2026-12-14T03:10:00.123456789Z")));
        String json = "{\"day\":\"2026-12-14\",\"time\":\"12:10:00\",\"created\":\"2026-12-14T03:10:00.123456789Z\"}";
        assertEquals(json, mapper.toJson(row));
        assertEquals(row, mapper.fromBytes(mapper.toBytes(row), JdbcRow.class));
        assertEquals("{\"date\":\"2026-12-14\"}", mapper.toJson(Map.of("date", row.day())));
        assertEquals("{\"day\":\"2026-12-14\",\"times\":[\"12:10:00\"]}",
                mapper.toJson(new LegacyDates(row.day(), List.of(row.time()))));
        assertThrows(JsonException.class, () -> mapper.fromJson("\"2026-02-30\"", Date.class));
    }

    @Test
    void numberUsesExactUntypedConversionsForScalarsAndContainers() {
        String json = "[1,9223372036854775808,0.123456789123456789,1e3]";
        List<Number> values = mapper.fromJson(json, new TypeRef<List<Number>>() {});
        assertEquals(List.of(1L, new BigInteger("9223372036854775808"),
                new BigDecimal("0.123456789123456789"), new BigDecimal("1e3")), values);
        assertEquals(mapper.fromJson(json, Object.class), values);
        assertArrayEquals(values.toArray(), mapper.fromJson(json, Number[].class));
        assertEquals(1L, mapper.fromJson("1", Number.class));
        assertEquals(new BigDecimal("1.25"), mapper.fromJson("\"1.25\"", Number.class));
        assertEquals(Long.MIN_VALUE, mapper.fromJson("\"-9223372036854775808\"", Number.class));
        assertNull(mapper.fromJson("null", Number.class));
        assertThrows(JsonException.class, () -> mapper.fromJson("true", Number.class));
    }

    public enum Mode {
        A {
            @Override
            public String toString() {
                return "first";
            }
        }, B
    }

    @Test
    void enumWithConstantBodyUsesDeclaringTypeAndHonorsHandlers() {
        assertEquals("\"A\"", mapper.toJson(Mode.A));
        assertEquals("[\"A\",\"B\"]", mapper.toJson(List.of(Mode.A, Mode.B)));
        assertEquals("[\"A\",\"B\"]", mapper.toJson(Mode.values()));
        assertSame(Mode.A, mapper.fromJson("\"A\"", Mode.class));
        var custom = JsonMapper.builder().register(new JsonTypeHandler<Mode>() {
            public boolean supports(Type type) { return type == Mode.class; }
            public void write(JsonWriterContext context, Mode value) { context.write(value.toString()); }
            public Mode read(JsonReaderContext context, Type type) { return Mode.A; }
        }).build();
        assertEquals("[\"first\",\"B\"]", custom.toJson(List.of(Mode.A, Mode.B)));
    }
}

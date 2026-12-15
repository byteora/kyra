package org.byteora.kyra.json;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.exc.JacksonIOException;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.*;
import java.util.*;

import static org.byteora.kyra.json.JsonMetadata.*;

final class JsonScalarReader {
    private JsonScalarReader() {}

    static Object readSimpleValue(JsonParser parser, Class<?> rawType) {
        if (!parser.currentToken().isScalarValue()) {
            throw coercionError(parser, rawType, null);
        }
        try {
            return readSimpleValue0(parser, rawType);
        } catch (JsonException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw coercionError(parser, rawType, ex);
        }
    }

    private static Object readSimpleValue0(JsonParser parser, Class<?> rawType) {
        if (rawType == String.class) {
            // getValueAsString coerces numbers and booleans to their textual form (123, true).
            return parser.getValueAsString();
        }
        if (rawType == boolean.class || rawType == Boolean.class) {
            return readBoolean(parser, rawType);
        }
        if (isNumeric(rawType)) {
            return readNumeric(parser, rawType);
        }
        if (rawType == char.class || rawType == Character.class) {
            String value = parser.getValueAsString();
            if (value == null || value.isEmpty()) return defaultValue(rawType);
            if (value.length() != 1) throw new IllegalArgumentException("Expected a single Java char");
            return value.charAt(0);
        }
        if (rawType.isEnum()) {
            return resolveEnum(rawType, parser.getValueAsString());
        }
        String value = parser.getValueAsString();
        if (rawType == UUID.class) {
            return UUID.fromString(value);
        }
        if (rawType == LocalDate.class) {
            return LocalDate.parse(value);
        }
        if (rawType == LocalDateTime.class) {
            return LocalDateTime.parse(value);
        }
        if (rawType == OffsetDateTime.class) {
            return OffsetDateTime.parse(value);
        }
        if (rawType == ZonedDateTime.class) {
            return ZonedDateTime.parse(value);
        }
        if (rawType == Instant.class) {
            return Instant.parse(value);
        }
        if (rawType == LocalTime.class) {
            return LocalTime.parse(value);
        }
        if (rawType == OffsetTime.class) {
            return OffsetTime.parse(value);
        }
        // A java.util.Date field can carry a JDBC DATE or TIME. Preserve the subtype for
        // those unambiguous wire formats instead of inventing a timezone or date.
        boolean legacyString = rawType == Date.class && parser.currentToken() == JsonToken.VALUE_STRING;
        if (rawType == java.sql.Date.class || legacyString && value.length() == 10 && value.charAt(4) == '-') {
            return java.sql.Date.valueOf(LocalDate.parse(value));
        }
        if (rawType == java.sql.Time.class || legacyString && value.length() >= 8 && value.charAt(2) == ':') {
            LocalTime local = LocalTime.parse(value);
            if (local.getNano() % 1_000_000 != 0) {
                throw new IllegalArgumentException("JDBC Time only supports millisecond precision");
            }
            java.sql.Time time = java.sql.Time.valueOf(local);
            time.setTime(time.getTime() + local.getNano() / 1_000_000);
            return time;
        }
        if (rawType == Date.class || rawType == java.sql.Timestamp.class) {
            // Accept an epoch-millis number or an ISO-8601 instant string; mirrors the ISO write form
            // and tolerates the numeric-timestamp form other libraries emit.
            Instant instant = parser.currentToken() == JsonToken.VALUE_NUMBER_INT
                    ? Instant.ofEpochMilli(parser.getLongValue()) : Instant.parse(value);
            if (rawType == Date.class && instant.getNano() % 1_000_000 == 0) {
                return Date.from(instant);
            }
            // Date fields may hold JDBC timestamps. Keep the nanos when Date would truncate them.
            // Timestamp.from checks whole seconds, but its fractional milliseconds can still wrap.
            instant.toEpochMilli();
            return java.sql.Timestamp.from(instant);
        }
        return null;
    }

    /**
     * Coerces the current token to a boolean the way Jackson databind does: native JSON booleans
     * pass through, numbers are true when non-zero, and the strings {@code true}/{@code false}/{@code 1}/{@code 0}
     * (case-insensitive, trimmed) are accepted. A blank string yields the type's default.
     */
    private static Object readBoolean(JsonParser parser, Class<?> rawType) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_TRUE) {
            return Boolean.TRUE;
        }
        if (token == JsonToken.VALUE_FALSE) {
            return Boolean.FALSE;
        }
        if (token == JsonToken.VALUE_NUMBER_FLOAT) {
            // Decimal exponents below the double range are still non-zero JSON numbers.
            return parser.getDecimalValue().signum() != 0;
        }
        if (token == JsonToken.VALUE_NUMBER_INT) {
            return parser.getDoubleValue() != 0d;
        }
        String text = parser.getValueAsString();
        if (text != null) {
            text = text.trim();
            if (text.isEmpty()) {
                return defaultValue(rawType);
            }
            if (text.equalsIgnoreCase("true") || text.equals("1")) {
                return Boolean.TRUE;
            }
            if (text.equalsIgnoreCase("false") || text.equals("0")) {
                return Boolean.FALSE;
            }
        }
        throw new IllegalArgumentException("not a boolean: " + text);
    }

    static Number readNumber(JsonParser parser) {
        if (parser.currentToken() == JsonToken.VALUE_NUMBER_FLOAT) {
            return parser.getDecimalValue();
        }
        return parser.getNumberType() == JsonParser.NumberType.BIG_INTEGER
                ? parser.getBigIntegerValue() : parser.getLongValue();
    }

    /**
     * Coerces the current token to the requested numeric type, accepting both JSON numbers and
     * numeric strings (e.g. {@code "123"}). Fractional inputs are truncated toward zero when the
     * target is integral, mirroring Jackson databind; out-of-range values fail loudly.
     */
    private static Object readNumeric(JsonParser parser, Class<?> rawType) {
        JsonToken token = parser.currentToken();
        if (token.isNumeric()) {
            if (rawType == Number.class) {
                return readNumber(parser);
            }
            if (rawType == double.class || rawType == Double.class) {
                return finiteDouble(parser.getDoubleValue());
            }
            if (rawType == float.class || rawType == Float.class) {
                return finiteFloat(parser.getFloatValue());
            }
        }
        if (token == JsonToken.VALUE_NUMBER_INT) {
            if (rawType == BigInteger.class) {
                return parser.getBigIntegerValue();
            }
            if (rawType == BigDecimal.class) {
                return parser.getDecimalValue();
            }
            return narrowIntegral(parser.getLongValue(), rawType);
        }
        if (token == JsonToken.VALUE_STRING) {
            String text = parser.getValueAsString();
            text = text == null ? "" : text.trim();
            if (text.isEmpty()) {
                return defaultValue(rawType);
            }
            if (rawType == Number.class) {
                if (text.indexOf('.') >= 0 || text.indexOf('e') >= 0 || text.indexOf('E') >= 0) {
                    return new BigDecimal(text);
                }
                BigInteger integer = new BigInteger(text);
                return integer.bitLength() < Long.SIZE ? integer.longValue() : integer;
            }
            return fromBigDecimal(new BigDecimal(text), rawType);
        }
        // VALUE_NUMBER_FLOAT, or any other token that getDecimalValue can coerce.
        return fromBigDecimal(parser.getDecimalValue(), rawType);
    }

    private static Object fromBigDecimal(BigDecimal number, Class<?> rawType) {
        if (rawType == BigDecimal.class) {
            return number;
        }
        if (rawType == BigInteger.class) {
            return number.toBigInteger();
        }
        if (rawType == double.class || rawType == Double.class) {
            return finiteDouble(number.doubleValue());
        }
        if (rawType == float.class || rawType == Float.class) {
            return finiteFloat(number.floatValue());
        }
        // toBigInteger truncates any fraction toward zero; longValueExact then guards the range.
        return narrowIntegral(number.toBigInteger().longValueExact(), rawType);
    }

    private static Object narrowIntegral(long value, Class<?> rawType) {
        if (rawType == long.class || rawType == Long.class) {
            return value;
        }
        if (rawType == int.class || rawType == Integer.class) {
            return (int) requireRange(value, Integer.MIN_VALUE, Integer.MAX_VALUE, rawType);
        }
        if (rawType == short.class || rawType == Short.class) {
            return (short) requireRange(value, Short.MIN_VALUE, Short.MAX_VALUE, rawType);
        }
        return (byte) requireRange(value, Byte.MIN_VALUE, Byte.MAX_VALUE, rawType);
    }

    static long requireRange(long value, long min, long max, Class<?> rawType) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(value + " out of range for " + typeName(rawType));
        }
        return value;
    }

    private static boolean isNumeric(Class<?> rawType) {
        return rawType == byte.class || rawType == Byte.class
                || rawType == short.class || rawType == Short.class
                || rawType == int.class || rawType == Integer.class
                || rawType == long.class || rawType == Long.class
                || rawType == float.class || rawType == Float.class
                || rawType == double.class || rawType == Double.class
                || rawType == BigInteger.class || rawType == BigDecimal.class || rawType == Number.class;
    }

    static boolean isScalarType(Class<?> rawType) {
        return rawType == String.class
                || rawType == char.class || rawType == Character.class
                || rawType == boolean.class || rawType == Boolean.class
                || isNumeric(rawType)
                || rawType.isEnum()
                || rawType == UUID.class
                || rawType == LocalDate.class || rawType == LocalDateTime.class
                || rawType == OffsetDateTime.class || rawType == ZonedDateTime.class
                || rawType == Instant.class
                || rawType == LocalTime.class || rawType == OffsetTime.class
                || rawType == Date.class || rawType == java.sql.Date.class
                || rawType == java.sql.Time.class || rawType == java.sql.Timestamp.class;
    }

    static Object readScalar(JsonParser parser, Class<?> rawType) {
        if (parser.currentToken() == JsonToken.VALUE_NULL) {
            return defaultValue(rawType);
        }
        return readSimpleValue(parser, rawType);
    }

    static boolean readBooleanValue(JsonParser parser, Class<?> rawType) {
        return (Boolean) readBoolean(parser, rawType);
    }

    static long readIntegralValue(JsonParser parser, Class<?> rawType) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_NUMBER_INT) {
            return parser.getLongValue();
        }
        // Coerce decimals exactly: double would round integers beyond 2^53 and saturate on overflow.
        return ((Number) readNumeric(parser, rawType)).longValue();
    }

    private static double finiteDouble(double value) {
        if (!Double.isFinite(value)) {
            throw new ArithmeticException("Value out of range for double");
        }
        return value;
    }

    private static float finiteFloat(float value) {
        if (!Float.isFinite(value)) {
            throw new ArithmeticException("Value out of range for float");
        }
        return value;
    }

    static double readDoubleValue(JsonParser parser) {
        return parser.currentToken().isNumeric() ? finiteDouble(parser.getDoubleValue())
                : (double) readNumeric(parser, double.class);
    }

    static float readFloatValue(JsonParser parser) {
        return parser.currentToken().isNumeric() ? finiteFloat(parser.getFloatValue())
                : (float) readNumeric(parser, float.class);
    }

    static Object defaultValue(Class<?> rawType) {
        if (!rawType.isPrimitive()) {
            return null;
        }
        if (rawType == boolean.class) {
            return false;
        }
        if (rawType == char.class) {
            return '\0';
        }
        if (rawType == byte.class) {
            return (byte) 0;
        }
        if (rawType == short.class) {
            return (short) 0;
        }
        if (rawType == int.class) {
            return 0;
        }
        if (rawType == long.class) {
            return 0L;
        }
        if (rawType == float.class) {
            return 0F;
        }
        if (rawType == double.class) {
            return 0D;
        }
        return null;
    }

    static void expect(JsonParser parser, JsonToken expectedToken) {
        if (parser.currentToken() != expectedToken) {
            throw new JsonReadException(null, "", "expected JSON " + expectedToken
                    + " but found " + parser.currentToken());
        }
    }

    static JsonReadException coercionError(JsonParser parser, Class<?> rawType, Throwable cause) {
        if (cause instanceof JacksonIOException io) {
            throw io;
        }
        if (cause instanceof ArithmeticException && (rawType == double.class || rawType == Double.class
                || rawType == float.class || rawType == Float.class)) {
            return new JsonReadException(null, "", cause.getMessage() + renderToken(parser), cause);
        }
        String detail = "expected " + typeName(rawType) + " but found JSON "
                + parser.currentToken() + renderToken(parser);
        return new JsonReadException(null, "", detail, cause);
    }

    private static String renderToken(JsonParser parser) {
        String text = tokenText(parser);
        return text == null ? "" : " (" + text + ")";
    }

    private static String tokenText(JsonParser parser) {
        try {
            return parser.getValueAsString();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static String renderValue(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof CharSequence) {
            return "\"" + value + "\"";
        }
        return String.valueOf(value);
    }

    static String typeName(Class<?> rawType) {
        if (rawType == null) {
            return "Object";
        }
        return rawType.getSimpleName();
    }

    /**
     * Carries the location (root type plus a dotted/indexed path) of a failed read so the final
     * message can point at the exact field, e.g. {@code Order.items[2].active}. Each enclosing
     * structural reader prepends its own segment as the exception propagates outward.
     */
    static final class JsonReadException extends JsonException {
        private final String root;
        private final String path;
        private final String detail;

        JsonReadException(String root, String path, String detail, Throwable cause) {
            super(render(root, path, detail), cause);
            this.root = root;
            this.path = path;
            this.detail = detail;
        }

        JsonReadException(String root, String path, String detail) {
            this(root, path, detail, null);
        }

        JsonReadException prepend(String segment) {
            return new JsonReadException(root, segment + path, detail, getCause());
        }

        JsonReadException withRoot(String newRoot) {
            return new JsonReadException(newRoot, path, detail, getCause());
        }

        private static String render(String root, String path, String detail) {
            String location = (root == null ? "" : root) + path;
            if (location.isEmpty()) {
                location = "<root>";
            }
            return "Failed to read JSON at " + location + ": " + detail;
        }
    }
}

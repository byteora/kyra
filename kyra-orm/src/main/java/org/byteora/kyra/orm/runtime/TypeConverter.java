package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.core.EnumSupport;
import org.byteora.kyra.core.IEnum;
import org.byteora.kyra.core.runtime.RuntimeTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class TypeConverter {
    private static final Logger logger = LoggerFactory.getLogger(TypeConverter.class);
    private static final int MAX_OBJECT_WARNINGS = 256;
    private static final Set<String> WARNED_OBJECT_TARGETS = ConcurrentHashMap.newKeySet();
    private static final Map<Class<?>, Object> PRIMITIVE_DEFAULTS = Map.of(
            boolean.class, false, byte.class, (byte) 0, short.class, (short) 0, char.class, '\0',
            int.class, 0, long.class, 0L, float.class, 0F, double.class, 0D);

    private static final CustomTypeConverter[] EMPTY = new CustomTypeConverter[0];
    // Publish only complete snapshots. Per-column reads need neither a lock nor an iterator.
    private volatile CustomTypeConverter[] customConverters = EMPTY;

    public synchronized TypeConverter register(CustomTypeConverter converter) {
        if (converter == null) return this;
        var next = Arrays.copyOf(customConverters, customConverters.length + 1);
        next[next.length - 1] = converter;
        customConverters = next;
        return this;
    }

    public synchronized void clearCustomConverters() {
        customConverters = EMPTY;
    }

    public <T> T cast(ResultSet resultSet, int index, Class<T> targetType) throws SQLException {
        return cast(resultSet, index, targetType, null, null);
    }

    /** Java's default value for an absent column or SQL NULL, including null for reference types. */
    public static Object defaultValue(Class<?> type) {
        return type.isPrimitive() ? PRIMITIVE_DEFAULTS.get(type) : null;
    }

    public <T> T cast(ResultSet resultSet, int index, Class<T> targetType, String columnName, String fieldName) throws SQLException {
        try {
            Object fallback = defaultValue(targetType);
            if (fallback != null) {
                // JDBC and custom converters expect the wrapper even for a primitive destination.
                Object value = doCast(resultSet, index, fallback.getClass(), columnName, fieldName);
                @SuppressWarnings("unchecked")
                T result = (T) (value == null ? fallback : value);
                return result;
            }
            return doCast(resultSet, index, targetType, columnName, fieldName);
        } catch (SqlExecutorException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            // A forward-only driver may not permit reading the column again for diagnostics.
            throw conversionFailure(null, targetType, columnName, fieldName, ex);
        }
    }

    public Object fieldToColumn(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof IEnum<?>) {
            return EnumSupport.toValue(value);
        }
        Class<?> sourceType = value.getClass();
        for (CustomTypeConverter converter : customConverters) {
            if (converter.supports(sourceType)) {
                return converter.fieldToColumn(value);
            }
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private <T> T doCast(ResultSet resultSet, int index, Class<T> targetType,
                         String columnName, String fieldName) throws SQLException {
        for (CustomTypeConverter converter : customConverters) {
            if (converter.supports(targetType)) {
                return converter.columnToField(resultSet, index, targetType);
            }
        }
        if (EnumSupport.isIEnum(targetType)) {
            Class<?> codeType = RuntimeTypes.rawClass(EnumSupport.valueType(targetType));
            Object columnValue = readJdbcValue(resultSet, index, codeType, columnName, fieldName);
            if (columnValue == null) {
                return null;
            }
            try {
                return (T) EnumSupport.parse(targetType.asSubclass(Enum.class), columnValue);
            } catch (IllegalArgumentException ex) {
                throw conversionFailure(columnValue, targetType, columnName, fieldName, ex);
            }
        }
        return readJdbcValue(resultSet, index, targetType, columnName, fieldName);
    }

    private <T> T readJdbcValue(ResultSet resultSet, int index, Class<T> targetType,
                                String columnName, String fieldName) throws SQLException {
        if (targetType == Character.class) {
            // Character is not a portable JDBC target; some drivers silently take the first char.
            String text = resultSet.getString(index);
            if (text == null) return null;
            if (text.length() != 1) {
                throw conversionFailure(text, targetType, columnName, fieldName,
                        new IllegalArgumentException("Expected a single character, got length " + text.length()));
            }
            return targetType.cast(text.charAt(0));
        }
        if (targetType == Object.class || targetType == Number.class) {
            if (targetType == Object.class) {
                warnObjectFallback(columnName, fieldName);
            }
            // JDBC has no portable Number conversion. Preserve the driver's exact type and precision.
            Object value = resultSet.getObject(index);
            try {
                return targetType.cast(value);
            } catch (ClassCastException ex) {
                throw conversionFailure(value, targetType, columnName, fieldName, ex);
            }
        }
        return resultSet.getObject(index, targetType);
    }

    private SqlExecutorException conversionFailure(Object value, Class<?> targetType, String columnName, String fieldName, RuntimeException cause) {
        StringBuilder message = new StringBuilder("Failed to convert result");
        if (columnName != null || fieldName != null) {
            message.append(" from");
            if (columnName != null) {
                message.append(" column '").append(columnName).append("'");
            }
            if (fieldName != null) {
                message.append(" to field '").append(fieldName).append("'");
            }
        }
        if (value != null) message.append(" from type ").append(value.getClass().getName());
        message.append(" to type ").append(targetType.getName());
        return new SqlExecutorException(message.toString(), cause);
    }

    private void warnObjectFallback(String columnName, String fieldName) {
        String location = (columnName == null ? "<unknown column>" : columnName)
                + " -> " + (fieldName == null ? "<scalar result>" : fieldName);
        if (WARNED_OBJECT_TARGETS.size() >= MAX_OBJECT_WARNINGS || !WARNED_OBJECT_TARGETS.add(location)) {
            return;
        }
        logger.warn("Result type resolved to Object for {}. Falling back to ResultSet.getObject(index); "
                + "declare the complete generic type with TypeRef to enable deterministic conversion.", location);
    }
}

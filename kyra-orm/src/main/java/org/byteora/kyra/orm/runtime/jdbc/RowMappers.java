package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.core.runtime.Reflector;
import org.byteora.kyra.core.runtime.ReflectorRegistry;
import org.byteora.kyra.core.runtime.RuntimeTypes;
import org.byteora.kyra.orm.runtime.RowMapper;
import org.byteora.kyra.orm.runtime.TypeConverter;

import java.lang.reflect.Type;

/** Chooses a scalar, map, or reflector-backed mapper for one query. */
final class RowMappers {
    private RowMappers() {
    }

    @SuppressWarnings("unchecked")
    static <T> RowMapper<T> create(Type elementType, TypeConverter typeConverter) {
        Class<T> resultType = (Class<T>) RuntimeTypes.rawClass(elementType);
        if (java.util.Map.class.isAssignableFrom(resultType)) {
            return new MapRowMapper<>(resultType, elementType, typeConverter);
        }
        Reflector<T> reflector = ReflectorRegistry.get(resultType);
        if (reflector == null) {
            return resultSet -> typeConverter.cast(resultSet, 1, resultType);
        }
        return new GeneratedRowMapper<>(resultType, elementType, reflector, typeConverter);
    }
}

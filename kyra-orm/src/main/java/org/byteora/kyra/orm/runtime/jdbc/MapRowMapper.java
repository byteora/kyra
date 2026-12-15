package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.core.runtime.RuntimeTypes;
import org.byteora.kyra.orm.runtime.RowMapper;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.TypeConverter;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Each query owns its labels, including aliases and duplicate column names. */
final class MapRowMapper<T> implements RowMapper<T> {
    private final Class<T> resultType;
    private final Class<?> valueType;
    private final TypeConverter converter;
    private final boolean sorted;
    private String[] labels;

    MapRowMapper(Class<T> resultType) {
        this(resultType, resultType, new TypeConverter());
    }

    MapRowMapper(Class<T> resultType, Type elementType, TypeConverter converter) {
        this.resultType = resultType;
        this.converter = converter;
        sorted = !resultType.isAssignableFrom(LinkedHashMap.class);
        if (sorted && !resultType.isAssignableFrom(TreeMap.class)) {
            throw new SqlExecutorException("Unsupported Map row type: " + resultType.getName());
        }
        if (elementType instanceof ParameterizedType parameterized) {
            Type[] arguments = parameterized.getActualTypeArguments();
            if (arguments.length != 2 || RuntimeTypes.rawClass(arguments[0]) != String.class) {
                throw new SqlExecutorException("Map row keys must be String column labels: " + elementType);
            }
            valueType = RuntimeTypes.rawClass(arguments[1]);
        } else {
            valueType = Object.class;
        }
    }

    @Override
    public T mapRow(ResultSet resultSet) throws SQLException {
        if (labels == null) {
            ResultSetMetaData metadata = resultSet.getMetaData();
            labels = new String[metadata.getColumnCount()];
            for (int i = 0; i < labels.length; i++) {
                labels[i] = metadata.getColumnLabel(i + 1);
            }
        }
        Map<String, Object> row = sorted ? new TreeMap<>() : LinkedHashMap.newLinkedHashMap(labels.length);
        for (int i = 0; i < labels.length; i++) {
            Object value = valueType == Object.class ? resultSet.getObject(i + 1)
                    : converter.cast(resultSet, i + 1, valueType, labels[i], null);
            row.put(labels[i], value);
        }
        return resultType.cast(row);
    }
}

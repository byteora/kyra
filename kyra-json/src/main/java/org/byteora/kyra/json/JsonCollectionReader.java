package org.byteora.kyra.json;

import org.byteora.kyra.core.EnumSupport;
import org.byteora.kyra.core.runtime.Reflector;
import org.byteora.kyra.core.runtime.ReflectorRegistry;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;

import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.*;

import static org.byteora.kyra.json.JsonMetadata.*;
import static org.byteora.kyra.json.JsonScalarReader.*;

final class JsonCollectionReader {
    private final JsonValueReader reader;
    private final JsonMetadata metadata;

    JsonCollectionReader(JsonValueReader reader, JsonMetadata metadata) {
        this.reader = reader;
        this.metadata = metadata;
    }

    Object readArray(JsonParser parser, Class<?> rawType, Type elementType) throws IOException {
        expect(parser, JsonToken.START_ARRAY);
        Class<?> componentType = rawType.getComponentType();
        if (componentType.isPrimitive()) {
            return readPrimitiveArray(parser, componentType);
        }
        // Build directly into a result list (no shared pooled scratch, which would corrupt nested
        // arrays via reentrancy), then materialize the exact-size typed array.
        ArrayList<Object> values = new ArrayList<>();
        readElementsInto(parser, values, elementType);
        Object[] array = (Object[]) Array.newInstance(componentType, values.size());
        return values.toArray(array);
    }

    /**
     * Reads a primitive array straight into the typed array, growing a primitive buffer instead of
     * collecting boxed values into a list and unboxing them via {@code Array.set}. Element coercion
     * and range checks match the per-field primitive path.
     */
    private Object readPrimitiveArray(JsonParser parser, Class<?> componentType) throws IOException {
        if (metadata.handler(componentType) == null) {
            if (componentType == int.class) {
                return readIntArrayBuffer(parser);
            }
            if (componentType == long.class) {
                return readLongArrayBuffer(parser);
            }
            if (componentType == double.class) {
                return readDoubleArrayBuffer(parser);
            }
        }
        // Handler-backed and less common primitive component types reuse the boxed path.
        ArrayList<Object> values = new ArrayList<>();
        readElementsInto(parser, values, componentType);
        Object array = Array.newInstance(componentType, values.size());
        for (int i = 0; i < values.size(); i++) {
            Array.set(array, i, values.get(i));
        }
        return array;
    }

    private int[] readIntArrayBuffer(JsonParser parser) throws IOException {
        int[] buffer = new int[16];
        int size = 0;
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (size == buffer.length) {
                buffer = Arrays.copyOf(buffer, buffer.length << 1);
            }
            try {
                buffer[size] = (int) requireRange(readIntegralValue(parser, int.class),
                        Integer.MIN_VALUE, Integer.MAX_VALUE, int.class);
            } catch (RuntimeException ex) {
                throw coercionError(parser, int.class, ex).prepend("[" + size + "]");
            }
            size++;
        }
        return Arrays.copyOf(buffer, size);
    }

    private long[] readLongArrayBuffer(JsonParser parser) throws IOException {
        long[] buffer = new long[16];
        int size = 0;
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (size == buffer.length) {
                buffer = Arrays.copyOf(buffer, buffer.length << 1);
            }
            try {
                buffer[size] = readIntegralValue(parser, long.class);
            } catch (RuntimeException ex) {
                throw coercionError(parser, long.class, ex).prepend("[" + size + "]");
            }
            size++;
        }
        return Arrays.copyOf(buffer, size);
    }

    private double[] readDoubleArrayBuffer(JsonParser parser) throws IOException {
        double[] buffer = new double[16];
        int size = 0;
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (size == buffer.length) {
                buffer = Arrays.copyOf(buffer, buffer.length << 1);
            }
            try {
                buffer[size] = readDoubleValue(parser);
            } catch (RuntimeException ex) {
                throw coercionError(parser, double.class, ex).prepend("[" + size + "]");
            }
            size++;
        }
        return Arrays.copyOf(buffer, size);
    }

    Collection<?> readCollection(JsonParser parser, Class<?> rawType, Type elementType) throws IOException {
        expect(parser, JsonToken.START_ARRAY);
        Collection<Object> result = newCollection(rawType);
        // Box directly into the result: primitive scratch buffers cannot represent nulls.
        readElementsInto(parser, result, elementType);
        return result;
    }

    private static Collection<Object> newCollection(Class<?> type) {
        if (type.isAssignableFrom(ArrayList.class)) return new ArrayList<>();
        if (type.isAssignableFrom(LinkedHashSet.class)) return new LinkedHashSet<>();
        if (type.isAssignableFrom(LinkedList.class)) return new LinkedList<>();
        if (type.isAssignableFrom(TreeSet.class)) return new TreeSet<>();
        if (type == ArrayDeque.class) return new ArrayDeque<>();
        throw new JsonReadException(null, "", "unsupported collection type " + type.getName());
    }

    private void readElementsInto(JsonParser parser, Collection<Object> target, Type elementType) throws IOException {
        Type resolved = metadata.resolveValueType(elementType, EMPTY_VARIABLES);
        Class<?> elementRaw = Types.rawType(resolved);
        int kind = metadata.scalarKind(resolved, elementRaw);

        // Homogeneous object lists (e.g. List<User>): resolve the element ClassPlan and its generic
        // bindings once, then read each element straight via readObject. This skips the per-element
        // readValue dispatch ladder and the classPlan ConcurrentHashMap lookup that dominate the cost
        // of large POJO lists.
        ObjectElementPlan objectPlan = kind == KIND_DELEGATE ? objectElementPlan(resolved, elementRaw) : null;
        int index = 0;
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            Object value;
            try {
                if (objectPlan != null) {
                    value = parser.currentToken() == JsonToken.VALUE_NULL ? null
                            : reader.readObject(parser, objectPlan.plan(), objectPlan.variables(), elementRaw);
                } else if (kind == KIND_DELEGATE) {
                    value = reader.readValue(parser, resolved, EMPTY_VARIABLES);
                } else {
                    value = readScalar(parser, elementRaw);
                }
            } catch (JsonReadException ex) {
                throw ex.prepend("[" + index + "]");
            }
            try {
                target.add(value);
            } catch (ClassCastException | NullPointerException ex) {
                // Sorted sets require comparable elements; some containers also reject null.
                throw new JsonReadException(null, "[" + index + "]",
                        "invalid element for " + typeName(target.getClass()), ex);
            }
            index++;
        }
    }

    /**
     * Returns a reusable plan when {@code resolved} is a plain reflectable object type (the
     * {@code readObject} case), or {@code null} when the element must go through the generic
     * {@code readValue} dispatch (handler-backed, {@code Object}, {@code IEnum}, scalar, array,
     * collection, or map element types).
     */
    private ObjectElementPlan objectElementPlan(Type resolved, Class<?> elementRaw) {
        if (elementRaw == Object.class
                || metadata.handler(resolved) != null
                || EnumSupport.isIEnum(elementRaw)
                || isScalarType(elementRaw)
                || elementRaw.isArray()
                || Collection.class.isAssignableFrom(elementRaw)
                || Map.class.isAssignableFrom(elementRaw)) {
            return null;
        }
        Reflector<?> reflector = ReflectorRegistry.get(elementRaw);
        if (reflector == null) {
            return null;
        }
        ClassPlan plan = metadata.classPlan(elementRaw);
        Map<TypeVariable<?>, Type> variables = resolved == elementRaw
                ? plan.rawTypeVariables() : Types.typeVariables(resolved);
        return new ObjectElementPlan(plan, variables);
    }

    private record ObjectElementPlan(ClassPlan plan, Map<TypeVariable<?>, Type> variables) {
    }
}

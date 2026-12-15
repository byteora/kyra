package org.byteora.kyra.json;

import org.byteora.kyra.core.EnumSupport;
import org.byteora.kyra.core.runtime.Reflector;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.exc.JacksonIOException;
import tools.jackson.core.json.JsonFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.*;

import static org.byteora.kyra.json.JsonMetadata.*;
import static org.byteora.kyra.json.JsonScalarReader.*;

final class JsonValueReader {
    private final JsonFactory jsonFactory;
    private final JsonMetadata metadata;
    private final JsonCollectionReader collections;
    private final boolean failOnUnknownProperties;

    JsonValueReader(JsonFactory jsonFactory, JsonMetadata metadata, boolean failOnUnknownProperties) {
        this.jsonFactory = jsonFactory;
        this.metadata = metadata;
        this.collections = new JsonCollectionReader(this, metadata);
        this.failOnUnknownProperties = failOnUnknownProperties;
    }

    <T> T fromJson(String json, Type type) {
        // String input already lives in the heap as UTF-16; re-encoding to UTF-8 for the byte parser
        // costs more than ReaderBasedJsonParser saves on large payloads. Use the byte parser only on
        // {@link #fromBytes(byte[], Type)} where the bytes are already available.
        try (JsonParser parser = jsonFactory.createParser(ObjectReadContext.empty(), new StringReader(json))) {
            return readRoot(parser, type);
        } catch (JsonReadException ex) {
            throw ex.withRoot(typeName(Types.rawType(type)));
        } catch (JacksonException | IOException ex) {
            throw new JsonException("Failed to read JSON", ex);
        }
    }

    <T> T fromBytes(byte[] json, Type type) {
        // The UTF-8 byte parser is jackson's fastest read path and avoids decoding the input into
        // an intermediate String first.
        try (JsonParser parser = jsonFactory.createParser(ObjectReadContext.empty(), json)) {
            return readRoot(parser, type);
        } catch (JsonReadException ex) {
            throw ex.withRoot(typeName(Types.rawType(type)));
        } catch (JacksonException | IOException ex) {
            throw new JsonException("Failed to read JSON", ex);
        }
    }

    <T> T readFrom(InputStream in, Type type) throws IOException {
        try (JsonParser parser = jsonFactory.createParser(ObjectReadContext.empty(), in)) {
            return readRoot(parser, type);
        } catch (JsonReadException ex) {
            throw ex.withRoot(typeName(Types.rawType(type)));
        } catch (JacksonIOException ex) {
            // Preserve transport errors instead of reporting malformed JSON to the client.
            throw ex.getCause();
        } catch (JacksonException ex) {
            throw new JsonException("Failed to read JSON", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T readRoot(JsonParser parser, Type type) throws IOException {
        if (parser.nextToken() == null) {
            throw new JsonException("JSON input is empty");
        }
        Object value = readValue(parser, type, EMPTY_VARIABLES);
        if (parser.nextToken() != null) {
            throw new JsonException("Unexpected trailing JSON content");
        }
        return (T) value;
    }

    Object readValue(JsonParser parser, Type type, Map<TypeVariable<?>, Type> variables) throws IOException {
        Type resolvedType = metadata.resolveValueType(type, variables);
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_NULL) {
            return defaultValue(Types.rawType(resolvedType));
        }
        JsonTypeHandler<Object> handler = metadata.handler(resolvedType);
        if (handler != null) {
            return handler.read(new ReaderContext(parser, variables), resolvedType);
        }
        Class<?> rawType = Types.rawType(resolvedType);
        if (rawType == Object.class) {
            return readUntyped(parser);
        }
        if (EnumSupport.isIEnum(rawType)) {
            return readIEnum(parser, rawType, variables);
        }
        if (isScalarType(rawType)) {
            return readSimpleValue(parser, rawType);
        }
        if (rawType.isArray()) {
            return collections.readArray(parser, rawType, Types.arrayElementType(resolvedType));
        }
        if (Collection.class.isAssignableFrom(rawType)) {
            return collections.readCollection(parser, rawType, Types.collectionElementType(resolvedType));
        }
        if (Map.class.isAssignableFrom(rawType)) {
            return readMap(parser, resolvedType);
        }
        return readObject(parser, resolvedType, rawType);
    }

    private Object readIEnum(JsonParser parser, Class<?> rawType, Map<TypeVariable<?>, Type> variables) throws IOException {
        Object encoded = readValue(parser, EnumSupport.valueType(rawType), variables);
        try {
            return EnumSupport.parse(rawType.asSubclass(Enum.class), encoded);
        } catch (IllegalArgumentException ex) {
            throw new JsonReadException(null, "", "no " + typeName(rawType)
                    + " constant matches value " + renderValue(encoded), ex);
        }
    }

    private Object readUntyped(JsonParser parser) {
        return switch (parser.currentToken()) {
            case START_OBJECT -> {
                Map<String, Object> map = new LinkedHashMap<>();
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    String fieldName = parser.currentName();
                    parser.nextToken();
                    map.put(fieldName, readUntyped(parser));
                }
                yield map;
            }
            case START_ARRAY -> {
                List<Object> list = new ArrayList<>();
                while (parser.nextToken() != JsonToken.END_ARRAY) {
                    list.add(readUntyped(parser));
                }
                yield list;
            }
            case VALUE_STRING -> parser.getValueAsString();
            case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> readNumber(parser);
            case VALUE_TRUE -> true;
            case VALUE_FALSE -> false;
            case VALUE_NULL -> null;
            default -> throw new JsonException("Unsupported JSON token: " + parser.currentToken());
        };
    }

    static Map<String, Object> newMap(Type type) {
        if (Types.rawType(Types.mapKeyType(type)) != String.class) {
            throw new JsonReadException(null, "", "Only Map<String, V> is supported for JSON objects");
        }
        Class<?> rawType = Types.rawType(type);
        if (rawType.isAssignableFrom(LinkedHashMap.class)) return new LinkedHashMap<>();
        if (rawType.isAssignableFrom(TreeMap.class)) return new TreeMap<>();
        throw new JsonReadException(null, "", "unsupported map type " + rawType.getName());
    }

    private Map<String, Object> readMap(JsonParser parser, Type type) throws IOException {
        expect(parser, JsonToken.START_OBJECT);
        Map<String, Object> map = newMap(type);
        Type valueType = Types.mapValueType(type);
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String fieldName = parser.currentName();
            parser.nextToken();
            map.put(fieldName, readValueField(parser, valueType, EMPTY_VARIABLES, fieldName));
        }
        return map;
    }

    private Object readObject(JsonParser parser, Type type, Class<?> rawType) throws IOException {
        ClassPlan plan = metadata.classPlan(rawType);
        Map<TypeVariable<?>, Type> variables = type == rawType ? plan.rawTypeVariables() : Types.typeVariables(type);
        return readObject(parser, plan, variables, rawType);
    }

    Object readObject(JsonParser parser, ClassPlan plan, Map<TypeVariable<?>, Type> variables, Class<?> rawType)
            throws IOException {
        expect(parser, JsonToken.START_OBJECT);
        if (!plan.hasFlatten()) {
            return readPlainObject(parser, plan, variables, rawType);
        }
        return readFlattenedObject(parser, plan, variables, rawType);
    }

    private Object readPlainObject(JsonParser parser, ClassPlan plan, Map<TypeVariable<?>, Type> variables, Class<?> rawType) throws IOException {
        // Common case: no-arg POJO. Stream each value straight into the instance instead of
        // collecting into Object[]/boolean[] then setting (saves two array allocations per object).
        // Jackson checks duplicate keys. Only aliases can bind distinct keys to the same slot.
        if (plan.constructor() == null) {
            Object instance = plan.reflector().newInstance();
            boolean[] seen = plan.plainByName().size() > plan.jsonNames().length
                    ? new boolean[plan.jsonNames().length] : null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String fieldName = parser.currentName();
                parser.nextToken();
                Integer fieldIndex = plan.plainByName().get(fieldName);
                if (fieldIndex != null) {
                    if (seen != null) claimField(seen, fieldIndex, fieldName);
                    setFieldFromParser(parser, plan.reflector(), plan, instance, fieldIndex, variables, fieldName);
                    continue;
                }
                if (failOnUnknownProperties) {
                    throw new JsonException("Unknown JSON property '" + fieldName + "' for " + rawType.getName());
                }
                parser.skipChildren();
            }
            return instance;
        }
        Object[] fieldValues = new Object[plan.jsonNames().length];
        boolean[] presentFields = new boolean[fieldValues.length];
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String fieldName = parser.currentName();
            parser.nextToken();
            Integer fieldIndex = plan.plainByName().get(fieldName);
            if (fieldIndex != null) {
                claimField(presentFields, fieldIndex, fieldName);
                fieldValues[fieldIndex] = readScalarOrDelegate(parser, plan, fieldIndex, variables, fieldName);
                continue;
            }
            if (failOnUnknownProperties) {
                throw new JsonException("Unknown JSON property '" + fieldName + "' for " + rawType.getName());
            }
            parser.skipChildren();
        }
        return instantiate(plan, fieldValues, presentFields);
    }

    private static void claimField(boolean[] present, int index, String name) {
        if (present[index]) {
            throw new JsonReadException(null, "." + name, "field supplied by both its name and alias");
        }
        present[index] = true;
    }

    private void setFieldFromParser(JsonParser parser, Reflector<Object> reflector, ClassPlan plan, Object instance,
                                    int index, Map<TypeVariable<?>, Type> variables, String fieldName) throws IOException {
        int kind = plan.scalarKinds()[index];
        Class<?> rawType = plan.fieldRawTypes()[index];
        if (isPrimitiveScalar(kind, rawType)) {
            try {
                setPrimitiveField(parser, reflector, instance, index, kind, rawType);
            } catch (JsonReadException ex) {
                throw ex.prepend("." + fieldName);
            }
            return;
        }
        reflector.set(instance, index, readScalarOrDelegate(parser, plan, index, variables, fieldName));
    }

    private void setPrimitiveField(JsonParser parser, Reflector<Object> reflector, Object instance, int index,
                                   int kind, Class<?> rawType) {
        try {
            if (parser.currentToken() == JsonToken.VALUE_NULL) {
                switch (kind) {
                    case KIND_BOOLEAN -> reflector.setBoolean(instance, index, false);
                    case KIND_BYTE -> reflector.setByte(instance, index, (byte) 0);
                    case KIND_SHORT -> reflector.setShort(instance, index, (short) 0);
                    case KIND_INT -> reflector.setInt(instance, index, 0);
                    case KIND_LONG -> reflector.setLong(instance, index, 0L);
                    case KIND_FLOAT -> reflector.setFloat(instance, index, 0f);
                    case KIND_DOUBLE -> reflector.setDouble(instance, index, 0d);
                    default -> reflector.set(instance, index, defaultValue(rawType));
                }
                return;
            }
            switch (kind) {
                case KIND_BOOLEAN -> reflector.setBoolean(instance, index, readBooleanValue(parser, rawType));
                case KIND_BYTE -> reflector.setByte(instance, index,
                        (byte) requireRange(readIntegralValue(parser, rawType), Byte.MIN_VALUE, Byte.MAX_VALUE, rawType));
                case KIND_SHORT -> reflector.setShort(instance, index,
                        (short) requireRange(readIntegralValue(parser, rawType), Short.MIN_VALUE, Short.MAX_VALUE, rawType));
                case KIND_INT -> reflector.setInt(instance, index,
                        (int) requireRange(readIntegralValue(parser, rawType), Integer.MIN_VALUE, Integer.MAX_VALUE, rawType));
                case KIND_LONG -> reflector.setLong(instance, index, readIntegralValue(parser, rawType));
                case KIND_FLOAT -> reflector.setFloat(instance, index, readFloatValue(parser));
                case KIND_DOUBLE -> reflector.setDouble(instance, index, readDoubleValue(parser));
                default -> throw new IllegalStateException("Unsupported primitive scalar kind: " + kind);
            }
        } catch (JsonReadException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw coercionError(parser, rawType, ex);
        }
    }

    /**
     * Reads a single field value. Scalar kinds bypass the generic {@code readValue} dispatch (type
     * resolution + handler scan + type-ladder) and go straight to the matching coercion, while a
     * JSON null yields the field's default. Everything else delegates to the generic engine.
     */
    private Object readScalarOrDelegate(JsonParser parser, ClassPlan plan, int index,
                                        Map<TypeVariable<?>, Type> variables, String fieldName) throws IOException {
        int kind = plan.scalarKinds()[index];
        Type input = plan.inputType(index);
        if (kind == KIND_DELEGATE || input != plan.fieldTypes()[index]) {
            return readValueField(parser, input, variables, fieldName);
        }
        try {
            return readScalar(parser, plan.fieldRawTypes()[index]);
        } catch (JsonReadException ex) {
            throw ex.prepend("." + fieldName);
        }
    }

    private Object readFlattenedObject(JsonParser parser, ClassPlan classPlan, Map<TypeVariable<?>, Type> variables, Class<?> rawType) throws IOException {
        FlattenLayout layout = new FlattenLayout(metadata, classPlan, variables, rawType, null);
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String fieldName = parser.currentName();
            parser.nextToken();
            FlattenLayout.Field field = layout.field(fieldName);
            if (field != null) {
                FlattenLayout.Node node = field.node();
                int index = field.index();
                claimField(node.present, index, fieldName);
                node.values[index] = readScalarOrDelegate(parser, node.plan, index, node.variables, fieldName);
                continue;
            }
            FlattenLayout.Dynamic map = layout.matchMap(fieldName);
            if (map != null) {
                String key = fieldName.substring(map.prefix().length());
                map.values().put(key, readValueField(parser, map.valueType(), EMPTY_VARIABLES, fieldName));
                continue;
            }
            if (failOnUnknownProperties) {
                throw new JsonException("Unknown JSON property '" + fieldName + "' for " + rawType.getName());
            }
            parser.skipChildren();
        }

        return finishFlattened(layout.root, true);
    }

    private Object instantiate(ClassPlan plan, Object[] fieldValues, boolean[] presentFields) {
        Reflector<Object> reflector = plan.reflector();
        ConstructorPlan constructor = plan.constructor();
        Object instance;
        if (constructor == null) {
            instance = reflector.newInstance();
        } else {
            Object[] args = constructor.defaults().clone();
            for (int i = 0; i < args.length; i++) {
                int slot = constructor.slots()[i];
                if (slot >= 0 && presentFields[slot]) args[i] = fieldValues[slot];
            }
            instance = reflector.newInstance(args);
        }
        for (int i = 0; i < fieldValues.length; i++) {
            if (presentFields[i] && (constructor == null || !constructor.bound()[i])) {
                reflector.set(instance, i, fieldValues[i]);
            }
        }
        return instance;
    }

    // Construct children before their parents, including constructor-bound objects. An empty
    // catch-all map alone must not cause an absent child to be instantiated.
    private Object finishFlattened(FlattenLayout.Node node, boolean root) {
        boolean matched = root;
        for (int i = 0; i < node.values.length; i++) {
            if (node.values[i] instanceof FlattenLayout.Node child) {
                node.values[i] = finishFlattened(child, false);
                node.present[i] = node.values[i] != null;
            } else if (node.plan.flattenPrefixes()[i] != null && node.values[i] instanceof Map<?, ?> map) {
                node.present[i] = true;
                matched |= !map.isEmpty();
                continue;
            }
            matched |= node.present[i];
        }
        return matched ? instantiate(node.plan, node.values, node.present) : null;
    }

    private Object readValueField(JsonParser parser, Type type, Map<TypeVariable<?>, Type> variables, String fieldName) throws IOException {
        try {
            return readValue(parser, type, variables);
        } catch (JsonReadException ex) {
            // Build the path segment only when reporting an error, keeping the happy path allocation-free.
            throw ex.prepend("." + fieldName);
        }
    }

    private final class ReaderContext implements JsonReaderContext {
        private final JsonParser parser;
        private final Map<TypeVariable<?>, Type> variables;

        private ReaderContext(JsonParser parser, Map<TypeVariable<?>, Type> variables) {
            this.parser = parser;
            this.variables = variables;
        }

        @Override
        public JsonParser parser() {
            return parser;
        }

        @Override
        public <T> T read(Class<T> type) {
            return read((Type) type);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T read(Type type) {
            try {
                return (T) readValue(parser, type, variables);
            } catch (IOException ex) {
                throw new JsonException("Failed to read JSON value", ex);
            }
        }
    }
}

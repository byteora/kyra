package org.byteora.kyra.json;

import org.byteora.kyra.core.EnumSupport;
import org.byteora.kyra.core.runtime.AnnotationMeta;
import org.byteora.kyra.core.runtime.ClassInfo;
import org.byteora.kyra.core.runtime.FieldInfo;
import org.byteora.kyra.core.runtime.ParameterInfo;
import org.byteora.kyra.core.runtime.Reflector;
import org.byteora.kyra.core.runtime.ReflectorRegistry;
import tools.jackson.core.SerializableString;
import tools.jackson.core.io.SerializedString;

import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class JsonMetadata {
    private static final String FLATTEN_ANNOTATION = "org.byteora.kyra.json.Flatten";

    // Per-field read/write strategies precomputed once per class. Anything not statically decidable
    // (generics, collections, maps, nested objects, custom handlers, IEnum) maps to KIND_DELEGATE
    // and falls back to the generic engine, preserving exact behaviour.
    static final int KIND_DELEGATE = 0;
    static final int KIND_STRING = 1;
    static final int KIND_BOOLEAN = 2;
    static final int KIND_INT = 3;
    static final int KIND_LONG = 4;
    static final int KIND_SHORT = 5;
    static final int KIND_BYTE = 6;
    static final int KIND_DOUBLE = 7;
    static final int KIND_FLOAT = 8;
    static final int KIND_BIG_INTEGER = 9;
    static final int KIND_BIG_DECIMAL = 10;
    static final int KIND_ENUM = 11;
    static final int KIND_STRINGIFY = 12;
    static final int KIND_DATE = 13;

    private final List<JsonTypeHandler<?>> handlers;

    private final Map<Class<?>, ClassPlan> classPlans = new ConcurrentHashMap<>();
    private final Map<Class<?>, JsonTypeHandler<Object>> handlerCache = new ConcurrentHashMap<>();

    static final Map<TypeVariable<?>, Type> EMPTY_VARIABLES = Map.of();
    private static final ClassValue<EnumLookup> ENUM_LOOKUPS = new ClassValue<>() {
        @Override
        protected EnumLookup computeValue(Class<?> type) {
            return EnumLookup.of(type);
        }
    };

    private static final JsonTypeHandler<Object> NO_HANDLER = new JsonTypeHandler<>() {
        @Override
        public boolean supports(Type type) {
            return false;
        }

        @Override
        public void write(JsonWriterContext context, Object value) {
        }

        @Override
        public Object read(JsonReaderContext context, Type type) {
            return null;
        }
    };

    JsonMetadata(List<JsonTypeHandler<?>> handlers) {
        this.handlers = List.copyOf(handlers);
    }

    static boolean isPrimitiveScalar(int kind, Class<?> rawType) {
        return rawType.isPrimitive()
                && kind >= KIND_BOOLEAN
                && kind <= KIND_FLOAT;
    }

    static String flattenPrefix(FieldInfo fieldInfo) {
        if (fieldInfo == null) {
            return null;
        }
        for (AnnotationMeta annotation : fieldInfo.annotations()) {
            if (FLATTEN_ANNOTATION.equals(annotation.type())) {
                String prefix = annotation.stringValue("prefix");
                return prefix == null ? "" : prefix;
            }
        }
        return null;
    }

    ClassPlan classPlan(Class<?> rawType) {
        ClassPlan cached = classPlans.get(rawType);
        // Registration can replace a reflector without changing the class or its registry index.
        if (cached != null && cached.reflector() == ReflectorRegistry.get(rawType)) {
            return cached;
        }
        return classPlans.compute(rawType, (type, current) -> {
            Reflector<Object> active = reflector(type);
            return current != null && current.reflector() == active ? current : buildClassPlan(type, active);
        });
    }

    /**
     * Pre-computes the type-argument-independent metadata for a class once and caches it: the
     * alias-resolved JSON name, declared type and {@code @Flatten} prefix per field, plus the
     * name/alias -> index maps used for property matching and constructor binding. This removes the
     * per-call {@code getField}, annotation scanning, name concatenation, and map rebuilds that
     * otherwise ran on every serialize/deserialize.
     */
    private ClassPlan buildClassPlan(Class<?> rawType, Reflector<Object> reflector) {
        String[] fields = reflector.getFields();
        int count = fields.length;
        Type[] fieldTypes = new Type[count];
        Class<?>[] fieldRawTypes = new Class<?>[count];
        String[] jsonNames = new String[count];
        SerializableString[] encodedNames = new SerializableString[count];
        SerializableString[][] enumConstantNames = new SerializableString[count][];
        String[] flattenPrefixes = new String[count];
        int[] scalarKinds = new int[count];
        Map<String, Integer> plainByName = new HashMap<>();
        Map<String, Integer> allByName = new HashMap<>();
        boolean hasFlatten = false;
        ClassInfo classInfo = reflector.getClassInfo();
        ParameterInfo[] params = classInfo == null || classInfo.params() == null
                ? Reflector.NO_PARAMS
                : classInfo.params();
        for (int i = 0; i < count; i++) {
            FieldInfo fieldInfo = reflector.getField(i);
            Type fieldType = fieldInfo == null ? Object.class : Types.declaredType(fieldInfo.type(), rawType, fields[i]);
            fieldTypes[i] = fieldType;
            fieldRawTypes[i] = Types.rawType(fieldType);
            String alias = fieldInfo == null ? null : fieldInfo.alias();
            jsonNames[i] = alias == null || alias.isBlank() ? fields[i] : alias;
            encodedNames[i] = new SerializedString(jsonNames[i]);
            String flattenPrefix = flattenPrefix(fieldInfo);
            flattenPrefixes[i] = flattenPrefix;
            scalarKinds[i] = scalarKind(fieldType, fieldRawTypes[i]);
            if (scalarKinds[i] == KIND_ENUM) {
                enumConstantNames[i] = encodeEnumConstants(fieldRawTypes[i]);
            }
            bindName(allByName, fields[i], i, rawType);
            bindName(allByName, jsonNames[i], i, rawType);
            if (flattenPrefix == null) {
                plainByName.put(fields[i], i);
                plainByName.put(jsonNames[i], i);
            } else {
                hasFlatten = true;
            }
        }
        // typeVariables(rawType) walks the generic supertype chain via reflection; for the common
        // non-generic case (type == rawType) the binding never changes, so cache it once here instead
        // of recomputing per element when (de)serializing a homogeneous collection/array.
        Map<TypeVariable<?>, Type> rawTypeVariables = Types.typeVariables(rawType);
        ConstructorPlan constructor = constructorPlan(rawType, params, allByName, fieldTypes);
        return new ClassPlan(reflector, fieldTypes, fieldRawTypes, jsonNames, encodedNames, enumConstantNames,
                flattenPrefixes, scalarKinds, hasFlatten, Map.copyOf(plainByName), constructor,
                rawTypeVariables);
    }

    private static ConstructorPlan constructorPlan(Class<?> owner, ParameterInfo[] params,
                                                   Map<String, Integer> names, Type[] fields) {
        if (params.length == 0) return null;
        int[] slots = new int[params.length];
        Object[] defaults = new Object[params.length];
        boolean[] bound = new boolean[fields.length];
        Type[] inputs = fields;
        for (int i = 0; i < params.length; i++) {
            ParameterInfo parameter = params[i];
            Type type = Types.declaredType(parameter.type(), owner, null);
            Class<?> raw = Types.rawType(type);
            defaults[i] = JsonScalarReader.defaultValue(raw);
            int slot = names.getOrDefault(parameter.name(), -1);
            slots[i] = slot;
            if (slot < 0) continue;
            bound[slot] = true;
            if (type.equals(fields[slot])) continue;
            // Read a narrower constructor argument (e.g. int for a Number field) directly.
            // Keep the field's generic information when a constructor accepts a broader type.
            Class<?> field = Types.rawType(fields[slot]);
            if (field.isPrimitive()) field = JsonScalarReader.defaultValue(field).getClass();
            if (!raw.isAssignableFrom(field)) {
                if (inputs == fields) inputs = fields.clone();
                inputs[slot] = type;
            }
        }
        return new ConstructorPlan(slots, defaults, bound, inputs);
    }

    private static void bindName(Map<String, Integer> names, String name, int index, Class<?> rawType) {
        Integer previous = names.putIfAbsent(name, index);
        if (previous != null && previous != index) {
            throw new JsonException("Ambiguous JSON property '" + name + "' in " + rawType.getName());
        }
    }

    /**
     * Pre-encodes an enum's constant names as {@link SerializedString}, indexed by ordinal, so the
     * write path never re-escapes them. Returns {@code null} for non-enum types.
     */
    private static SerializableString[] encodeEnumConstants(Class<?> enumType) {
        Object[] constants = enumType.getEnumConstants();
        if (constants == null) {
            return null;
        }
        SerializableString[] names = new SerializableString[constants.length];
        for (int i = 0; i < constants.length; i++) {
            names[i] = new SerializedString(((Enum<?>) constants[i]).name());
        }
        return names;
    }

    static Enum<?> resolveEnum(Class<?> rawType, String name) {
        return ENUM_LOOKUPS.get(rawType).resolve(name);
    }

    /**
     * Prefer handlers for an exact wildcard or unbound variable. Otherwise dispatch through its
     * upper bound, including Object for erased values that need runtime handler lookup on write.
     */
    Type resolveValueType(Type type, Map<TypeVariable<?>, Type> variables) {
        Type resolved = Types.resolve(type, variables);
        if (resolved instanceof WildcardType wildcard && handler(resolved) == null) {
            return wildcard.getUpperBounds()[0];
        }
        if (resolved instanceof TypeVariable<?> variable && handler(resolved) == null) {
            return variable.getBounds()[0];
        }
        return resolved;
    }

    /**
     * Classifies a field's declared type into a fast-path scalar kind, or {@link #KIND_DELEGATE}
     * when the value must go through the generic engine. A registered handler, an {@code IEnum},
     * or any non-concrete/generic type all delegate so behaviour is identical to the slow path.
     */
    int scalarKind(Type fieldType, Class<?> rawType) {
        if (rawType == null || fieldType instanceof TypeVariable<?> || handler(fieldType) != null) {
            return KIND_DELEGATE;
        }
        // A subtype can have a handler even if the declared scalar type (e.g. Date) does not.
        if (!handlers.isEmpty() && !Modifier.isFinal(rawType.getModifiers())) {
            return KIND_DELEGATE;
        }
        if (rawType == String.class || rawType == char.class || rawType == Character.class) {
            return KIND_STRING;
        }
        if (rawType == boolean.class || rawType == Boolean.class) {
            return KIND_BOOLEAN;
        }
        if (rawType == int.class || rawType == Integer.class) {
            return KIND_INT;
        }
        if (rawType == long.class || rawType == Long.class) {
            return KIND_LONG;
        }
        if (rawType == short.class || rawType == Short.class) {
            return KIND_SHORT;
        }
        if (rawType == byte.class || rawType == Byte.class) {
            return KIND_BYTE;
        }
        if (rawType == double.class || rawType == Double.class) {
            return KIND_DOUBLE;
        }
        if (rawType == float.class || rawType == Float.class) {
            return KIND_FLOAT;
        }
        if (rawType == BigInteger.class) {
            return KIND_BIG_INTEGER;
        }
        if (rawType == BigDecimal.class) {
            return KIND_BIG_DECIMAL;
        }
        if (rawType.isEnum()) {
            return EnumSupport.isIEnum(rawType) ? KIND_DELEGATE : KIND_ENUM;
        }
        if (rawType == Date.class) {
            return KIND_DATE;
        }
        if (rawType == UUID.class
                || rawType == LocalDate.class || rawType == LocalDateTime.class
                || rawType == OffsetDateTime.class || rawType == ZonedDateTime.class
                || rawType == Instant.class
                || rawType == LocalTime.class || rawType == OffsetTime.class) {
            return KIND_STRINGIFY;
        }
        return KIND_DELEGATE;
    }

    @SuppressWarnings("unchecked")
    static Reflector<Object> reflector(Class<?> rawType) {
        Reflector<?> reflector = ReflectorRegistry.get(rawType);
        if (reflector == null) {
            throw new JsonException("No Reflector registered for " + rawType.getName()
                    + ". Add @Reflect and run kyra-processor so the ServiceLoader installer is generated.");
        }
        return (Reflector<Object>) reflector;
    }

    JsonTypeHandler<Object> handler(Type type) {
        if (handlers.isEmpty()) {
            return null;
        }
        // Cache the scan result for raw Class keys (the common handler target); these are bounded by
        // the number of classes seen, while arbitrary parameterized types still fall back to a scan.
        if (type instanceof Class<?> clazz) {
            JsonTypeHandler<Object> cached = handlerCache.get(clazz);
            if (cached != null) {
                return cached == NO_HANDLER ? null : cached;
            }
            JsonTypeHandler<Object> found = scanHandlers(type);
            handlerCache.put(clazz, found == null ? NO_HANDLER : found);
            return found;
        }
        return scanHandlers(type);
    }

    @SuppressWarnings("unchecked")
    private JsonTypeHandler<Object> scanHandlers(Type type) {
        for (JsonTypeHandler<?> handler : handlers) {
            if (handler.supports(type)) {
                return (JsonTypeHandler<Object>) handler;
            }
        }
        return null;
    }

    /**
     * Cached, type-argument-independent view of a reflectable class. Generic bindings still vary per
     * call and are resolved on top of this via the per-call {@code variables} map.
     */
    record ConstructorPlan(int[] slots, Object[] defaults, boolean[] bound, Type[] inputs) {}

    record ClassPlan(Reflector<Object> reflector,
                     Type[] fieldTypes,
                     Class<?>[] fieldRawTypes,
                     String[] jsonNames,
                     SerializableString[] encodedNames,
                     SerializableString[][] enumConstantNames,
                     String[] flattenPrefixes,
                     int[] scalarKinds,
                     boolean hasFlatten,
                     Map<String, Integer> plainByName,
                     ConstructorPlan constructor,
                     Map<TypeVariable<?>, Type> rawTypeVariables) {
        Type inputType(int index) {
            return constructor == null ? fieldTypes[index] : constructor.inputs()[index];
        }
    }

    /**
     * Precomputed enum constant names for linear scan lookup. Small enums (the common case) avoid
     * {@link Enum#valueOf}'s internal HashMap on every field read.
     */
    private static final class EnumLookup {
        private final Class<?> enumType;
        private final String[] names;
        private final Enum<?>[] constants;

        private EnumLookup(Class<?> enumType, String[] names, Enum<?>[] constants) {
            this.enumType = enumType;
            this.names = names;
            this.constants = constants;
        }

        private static EnumLookup of(Class<?> enumType) {
            Object[] values = enumType.getEnumConstants();
            if (values == null || values.length == 0) {
                return new EnumLookup(enumType, new String[0], new Enum<?>[0]);
            }
            String[] names = new String[values.length];
            Enum<?>[] constants = new Enum<?>[values.length];
            for (int i = 0; i < values.length; i++) {
                Enum<?> constant = (Enum<?>) values[i];
                names[i] = constant.name();
                constants[i] = constant;
            }
            return new EnumLookup(enumType, names, constants);
        }

        @SuppressWarnings("unchecked")
        private <E extends Enum<E>> E resolve(String name) {
            for (int i = 0; i < names.length; i++) {
                if (names[i].equals(name)) {
                    return (E) constants[i];
                }
            }
            throw new IllegalArgumentException("No enum constant " + enumType.getName() + "." + name);
        }
    }
}

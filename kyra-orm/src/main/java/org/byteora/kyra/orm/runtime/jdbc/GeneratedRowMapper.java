package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.core.runtime.FieldInfo;
import org.byteora.kyra.core.runtime.Reflector;
import org.byteora.kyra.core.runtime.ReflectorRegistry;
import org.byteora.kyra.core.runtime.ParameterInfo;
import org.byteora.kyra.core.runtime.RuntimeTypes;
import org.byteora.kyra.core.runtime.internal.ReflectorPlan;
import org.byteora.kyra.orm.runtime.RowMapper;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.TypeConverter;

import java.lang.ref.WeakReference;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

/**
 * Reflective {@link RowMapper} backed by a {@link Reflector}.
 *
 * <p>The first row establishes a {@link ColumnPlan column plan} that resolves each ResultSet column
 * to a type field binding (constructor arg or setter slot). Subsequent rows reuse the plan and
 * a pair of preallocated buffers, so mapping cost is dominated by JDBC reads and field writes.
 *
 * <p>Both plain POJOs (no-arg constructor + setters), Java records (all-args constructor), and
 * hybrid types (partial constructor + remaining setters) are supported.
 *
 * <p><b>Thread-safety:</b> instances are <i>not</i> thread-safe. Reuse within a single thread for
 * the duration of one result-set iteration.
 */
public final class GeneratedRowMapper<T> implements RowMapper<T> {

    private enum Strategy { SETTERS_ONLY, CONSTRUCTOR_ONLY, CONSTRUCTOR_WITH_SETTERS }

    private static final int[] NO_SLOTS = new int[0];
    private static final ClassValue<PlanCache> MAPPING_PLANS = new ClassValue<>() {
        @Override
        protected PlanCache computeValue(Class<?> type) {
            return new PlanCache();
        }
    };

    // The common case is a single lock-free lookup. A generic argument can come from
    // a shorter-lived class loader than its container, so neither its Type nor the
    // specialized plan (which contains the resolved classes) may be held strongly.
    private static final class PlanCache {
        private volatile MappingPlan raw;
        private WeakHashMap<Type, WeakReference<MappingPlan>> specialized;

        MappingPlan resolve(Class<?> type, Type genericType, Reflector<?> reflector) {
            MappingPlan cached = genericType == type ? raw : lookup(genericType);
            if (cached != null && cached.owner().refersTo(reflector)) return cached;
            // Reflectors may invoke user code; never call them under the cache lock.
            MappingPlan built = buildMappingPlan(type, genericType, reflector);
            if (genericType == type) raw = built;
            else store(genericType, built);
            return built;
        }

        private synchronized MappingPlan lookup(Type type) {
            var reference = specialized == null ? null : specialized.get(type);
            return reference == null ? null : reference.get();
        }

        private synchronized void store(Type type, MappingPlan plan) {
            if (specialized == null) specialized = new WeakHashMap<>();
            specialized.put(type, new WeakReference<>(plan));
        }
    }

    private final Reflector<T> reflector;
    private final TypeConverter typeConverter;
    private final MappingPlan mapping;
    private final Object[] constructorBuffer; // reused across rows (null if no constructor)
    private final Object[] setterBuffer;      // reused across rows (null if no mixed setters)

    private ColumnPlan plan;

    public GeneratedRowMapper(Class<T> type, Reflector<T> reflector, TypeConverter typeConverter) {
        this(type, type, reflector, typeConverter);
    }

    public GeneratedRowMapper(Class<T> type, Type genericType, Reflector<T> reflector, TypeConverter typeConverter) {
        Objects.requireNonNull(type, "type");
        Type effectiveType = genericType == null ? type : genericType;
        this.reflector = Objects.requireNonNull(reflector, "reflector");
        this.typeConverter = Objects.requireNonNull(typeConverter, "typeConverter");

        this.mapping = MAPPING_PLANS.get(type).resolve(type, effectiveType, reflector);
        this.constructorBuffer = mapping.usesConstructor() ? new Object[mapping.constructorDefaults.length] : null;
        this.setterBuffer = mapping.strategy == Strategy.CONSTRUCTOR_WITH_SETTERS ? new Object[mapping.setterFieldIndex.length] : null;
    }

    private static MappingPlan buildMappingPlan(Class<?> type, Type genericType, Reflector<?> reflector) {
        var metadata = ReflectorPlan.resolve(type, reflector);
        ParameterInfo[] constructorParams = metadata.parameters();
        if (type.isRecord() && constructorParams.length == 0) {
            throw new SqlExecutorException("No constructor metadata available for record type: " + type.getName());
        }
        Map<TypeVariable<?>, Class<?>> typeVariables = resolveTypeVariables(type, genericType);
        Object[] constructorDefaults = buildConstructorDefaults(constructorParams, typeVariables);

        FieldBinding[] bindings = buildFieldBindings(metadata, constructorParams, type.isRecord(), typeVariables);
        Map<String, FieldBinding> fieldByKey = buildFieldIndex(bindings);

        int setterCount = countSetterSlots(bindings);
        int[] setterFieldIndex = buildSetterFieldIndex(bindings, setterCount);

        boolean useConstructor = constructorParams.length > 0;
        boolean hasSetters = setterCount > 0;
        Strategy strategy = selectStrategy(useConstructor, hasSetters);
        return new MappingPlan(new WeakReference<>(reflector), strategy, fieldByKey, bindings.length,
                setterFieldIndex, constructorDefaults);
    }

    @Override
    public T mapRow(ResultSet resultSet) throws SQLException {
        ColumnPlan p = ensurePlan(resultSet);
        return switch (mapping.strategy) {
            case SETTERS_ONLY -> mapWithSetters(resultSet, p);
            case CONSTRUCTOR_ONLY -> mapWithConstructor(resultSet, p);
            case CONSTRUCTOR_WITH_SETTERS -> mapWithConstructorAndSetters(resultSet, p);
        };
    }

    // ==================== hot path ====================

    private T mapWithSetters(ResultSet rs, ColumnPlan p) throws SQLException {
        T instance = reflector.newInstance();
        for (ColumnBinding column : p.columns) {
            reflector.set(instance, column.field.fieldIndex, readColumn(rs, column));
        }
        return instance;
    }

    private T mapWithConstructor(ResultSet rs, ColumnPlan p) throws SQLException {
        Object[] args = freshConstructorArgs();
        for (ColumnBinding column : p.columns) {
            int argIndex = column.field.constructorArgIndex;
            if (argIndex >= 0) {
                args[argIndex] = readColumn(rs, column);
            }
        }
        return reflector.newInstance(args);
    }

    private T mapWithConstructorAndSetters(ResultSet rs, ColumnPlan p) throws SQLException {
        Object[] args = freshConstructorArgs();
        Object[] setters = setterBuffer;
        for (ColumnBinding column : p.columns) {
            Object value = readColumn(rs, column);
            FieldBinding field = column.field;
            int argIndex = field.constructorArgIndex;
            if (argIndex >= 0) {
                args[argIndex] = value;
            } else {
                setters[field.setterSlot] = value;
            }
        }
        T instance = reflector.newInstance(args);
        for (int slot : p.populatedSetterSlots) {
            reflector.set(instance, mapping.setterFieldIndex[slot], setters[slot]);
        }
        return instance;
    }

    private Object[] freshConstructorArgs() {
        Object[] buffer = constructorBuffer;
        System.arraycopy(mapping.constructorDefaults, 0, buffer, 0, mapping.constructorDefaults.length);
        return buffer;
    }

    private Object readColumn(ResultSet rs, ColumnBinding column) throws SQLException {
        return typeConverter.cast(rs, column.columnIndex, column.field.targetType, column.columnLabel, column.field.fieldName);
    }

    // ==================== column plan ====================

    private ColumnPlan ensurePlan(ResultSet resultSet) throws SQLException {
        ColumnPlan cached = plan;
        if (cached != null) {
            return cached;
        }
        ColumnPlan built = buildPlan(resultSet.getMetaData());
        plan = built;
        return built;
    }

    private ColumnPlan buildPlan(ResultSetMetaData metaData) throws SQLException {
        int columnCount = metaData.getColumnCount();
        ColumnBinding[] mapped = new ColumnBinding[columnCount];
        ColumnBinding[] preferred = new ColumnBinding[mapping.fieldCount];
        int candidateCount = 0;

        // Replace only on a stronger match so ties keep the first column, even if its value is null.
        for (int columnIndex = 1; columnIndex <= columnCount; columnIndex++) {
            String columnLabel = metaData.getColumnLabel(columnIndex);
            FieldBinding binding = resolveField(columnLabel);
            if (binding == null) {
                continue;
            }
            ColumnBinding candidate = new ColumnBinding(columnIndex, columnLabel, binding);
            mapped[candidateCount++] = candidate;
            ColumnBinding current = preferred[binding.fieldIndex];
            if (current == null || candidate.priority() > current.priority()) {
                preferred[binding.fieldIndex] = candidate;
            }
        }

        // Read only the selected columns, in JDBC column order.
        int[] setterSlots = new int[candidateCount];
        int mappedCount = 0;
        int setterCount = 0;
        for (int i = 0; i < candidateCount; i++) {
            ColumnBinding candidate = mapped[i];
            FieldBinding binding = candidate.field;
            if (preferred[binding.fieldIndex] != candidate) {
                continue;
            }
            mapped[mappedCount++] = candidate;
            if (binding.setterSlot >= 0) {
                setterSlots[setterCount++] = binding.setterSlot;
            }
        }
        ColumnBinding[] columns = mappedCount == mapped.length ? mapped : Arrays.copyOf(mapped, mappedCount);
        int[] populatedSetterSlots = setterCount == 0 ? NO_SLOTS : Arrays.copyOf(setterSlots, setterCount);
        return new ColumnPlan(columns, populatedSetterSlots);
    }

    private FieldBinding resolveField(String columnLabel) {
        if (columnLabel == null) {
            return null;
        }
        FieldBinding binding = mapping.fieldByKey.get(columnLabel);
        if (binding == null) {
            String lower = columnLabel.toLowerCase(Locale.ROOT);
            if (lower.equals(columnLabel)) return null;
            binding = mapping.fieldByKey.get(lower);
        }
        if (binding != null && binding.alias != null && !columnLabel.equals(binding.alias)) {
            return null;
        }
        return binding;
    }

    // ==================== construction ====================

    private static Strategy selectStrategy(boolean useConstructor, boolean hasSetters) {
        if (!useConstructor) {
            return Strategy.SETTERS_ONLY;
        }
        return hasSetters ? Strategy.CONSTRUCTOR_WITH_SETTERS : Strategy.CONSTRUCTOR_ONLY;
    }

    private static Object[] buildConstructorDefaults(ParameterInfo[] params, Map<TypeVariable<?>, Class<?>> typeVariables) {
        Object[] defaults = new Object[params.length];
        for (int i = 0; i < params.length; i++) {
            defaults[i] = TypeConverter.defaultValue(resolveTargetType(params[i].type(), typeVariables, null));
        }
        return defaults;
    }

    private static FieldBinding[] buildFieldBindings(ReflectorPlan metadata,
                                                     ParameterInfo[] constructorParams,
                                                     boolean isRecord,
                                                     Map<TypeVariable<?>, Class<?>> typeVariables) {
        FieldBinding[] bindings = new FieldBinding[metadata.size()];
        int setterSlot = 0;
        for (int i = 0; i < bindings.length; i++) {
            String fieldName = metadata.name(i);
            FieldInfo fieldInfo = metadata.field(i);
            if (fieldInfo == null) {
                throw new SqlExecutorException("Missing field metadata for property: " + fieldName);
            }
            int argIndex = indexOfParam(constructorParams, fieldName);
            Class<?> targetType = argIndex >= 0
                    ? resolveTargetType(constructorParams[argIndex].type(), typeVariables, null)
                    : resolveTargetType(fieldInfo.type(), typeVariables, fieldName);
            int slot = (argIndex < 0 && !isRecord) ? setterSlot++ : -1;
            String alias = fieldInfo.alias();
            if (alias != null && alias.isBlank()) alias = null;
            bindings[i] = new FieldBinding(i, fieldName, alias, targetType, argIndex, slot);
        }
        return bindings;
    }

    /** An explicit alias replaces all inferred names for that field. */
    private static Map<String, FieldBinding> buildFieldIndex(FieldBinding[] bindings) {
        Map<String, FieldBinding> index = new HashMap<>(bindings.length * 4);
        for (FieldBinding binding : bindings) {
            if (binding.alias != null) {
                claim(index, binding.alias, binding);
                // Reserve the folded key for cross-field collision checks only.
                claim(index, binding.alias.toLowerCase(Locale.ROOT), binding);
                continue;
            }
            String name = binding.fieldName;
            claim(index, name, binding);
            claim(index, name.toLowerCase(Locale.ROOT), binding);
            claim(index, camelToSnake(name), binding);
        }
        return Map.copyOf(index);
    }

    private static void claim(Map<String, FieldBinding> index, String key, FieldBinding binding) {
        FieldBinding previous = index.putIfAbsent(key, binding);
        if (previous != null && previous != binding) {
            throw new SqlExecutorException("Ambiguous column '" + key + "' for " + previous.fieldName
                    + " and " + binding.fieldName);
        }
    }

    private static int countSetterSlots(FieldBinding[] bindings) {
        int count = 0;
        for (FieldBinding binding : bindings) {
            if (binding.setterSlot >= 0) {
                count++;
            }
        }
        return count;
    }

    private static int[] buildSetterFieldIndex(FieldBinding[] bindings, int setterCount) {
        int[] index = new int[setterCount];
        for (FieldBinding binding : bindings) {
            int slot = binding.setterSlot;
            if (slot >= 0) {
                index[slot] = binding.fieldIndex;
            }
        }
        return index;
    }

    private static int indexOfParam(ParameterInfo[] params, String name) {
        for (int i = 0; i < params.length; i++) {
            if (params[i].name().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    // ==================== type helpers ====================

    private static Map<TypeVariable<?>, Class<?>> resolveTypeVariables(Class<?> rawType, Type genericType) {
        // Resolve each parent argument against its child's bindings before moving up the chain.
        Map<TypeVariable<?>, Class<?>> bindings = new LinkedHashMap<>();
        for (Class<?> owner = rawType; owner != null && owner != Object.class; owner = owner.getSuperclass()) {
            TypeVariable<?>[] variables = owner.getTypeParameters();
            Type[] arguments = genericType instanceof ParameterizedType p && p.getRawType() == owner
                    ? p.getActualTypeArguments() : variables;
            for (int i = 0; i < variables.length; i++) {
                Type argument = i < arguments.length ? arguments[i] : variables[i];
                Class<?> target = resolveTargetType(argument, bindings, null);
                if (target == Object.class && argument != variables[i]) {
                    // An unbounded wildcard still has to respect the declaration's upper bound.
                    target = resolveTargetType(variables[i], bindings, null);
                }
                bindings.put(variables[i], target);
            }
            genericType = owner.getGenericSuperclass();
        }
        return bindings;
    }

    private static Class<?> resolveTargetType(Type type, Map<TypeVariable<?>, Class<?>> bindings, String fieldName) {
        if (type instanceof WildcardType wildcard) {
            Type[] upper = wildcard.getUpperBounds();
            return upper.length == 0 ? Object.class : resolveTargetType(upper[0], bindings, fieldName);
        }
        if (type instanceof GenericArrayType array) {
            return resolveTargetType(array.getGenericComponentType(), bindings, fieldName).arrayType();
        }
        if (!(type instanceof TypeVariable<?> variable)) {
            return RuntimeTypes.rawClass(type);
        }
        Class<?> target = bindings.get(variable);
        if (variable.getGenericDeclaration() == RuntimeTypes.class) {
            // Generated metadata retains the variable name and bounds but not its declaring class.
            for (var entry : bindings.entrySet()) {
                if (!entry.getKey().getName().equals(variable.getName())) {
                    continue;
                }
                // Bindings are ordered child to parent. Only a repeated variable name needs
                // a lookup: inherited fields are exposed by the ancestor's generated reflector.
                if (target == null || (fieldName != null && hasMappedField(entry.getKey(), fieldName))) {
                    target = entry.getValue();
                }
            }
        }
        if (target != null) {
            return target;
        }
        Type[] bounds = variable.getBounds();
        return bounds.length == 0 ? Object.class : resolveTargetType(bounds[0], bindings, fieldName);
    }

    private static boolean hasMappedField(TypeVariable<?> variable, String fieldName) {
        Reflector<?> owner = ReflectorRegistry.get((Class<?>) variable.getGenericDeclaration());
        return owner != null && owner.hasField(fieldName);
    }

    /** Converts {@code displayName} → {@code display_name} and {@code HTTPStatus} → {@code http_status}. */
    private static String camelToSnake(String name) {
        if (name == null || name.isEmpty()) {
            return name;
        }
        StringBuilder builder = new StringBuilder(name.length() + 4);
        for (int i = 0; i < name.length(); i++) {
            char current = name.charAt(i);
            if (Character.isUpperCase(current)) {
                // Keep an acronym together. Split only when a capital starts a new word.
                if (i > 0 && (Character.isLowerCase(name.charAt(i - 1))
                        || i + 1 < name.length() && Character.isLowerCase(name.charAt(i + 1)))) {
                    builder.append('_');
                }
                builder.append(Character.toLowerCase(current));
            } else {
                builder.append(current);
            }
        }
        return builder.toString();
    }

    // ==================== value records ====================

    private record MappingPlan(WeakReference<Reflector<?>> owner,
                               Strategy strategy,
                               Map<String, FieldBinding> fieldByKey,
                               int fieldCount,
                               int[] setterFieldIndex,
                               Object[] constructorDefaults) {
        private boolean usesConstructor() {
            return strategy != Strategy.SETTERS_ONLY;
        }
    }

    private record FieldBinding(int fieldIndex,
                                String fieldName,
                                String alias,
                                Class<?> targetType,
                                int constructorArgIndex,
                                int setterSlot) {
    }

    private record ColumnBinding(int columnIndex,
                                 String columnLabel,
                                 FieldBinding field) {
        private int priority() {
            if (field.alias != null || columnLabel.equals(field.fieldName)) return 2;
            if (columnLabel.equalsIgnoreCase(field.fieldName)) return 1;
            return 0;
        }
    }

    private record ColumnPlan(ColumnBinding[] columns,
                              int[] populatedSetterSlots) {
    }
}

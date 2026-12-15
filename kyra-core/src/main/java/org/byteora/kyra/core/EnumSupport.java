package org.byteora.kyra.core;

import org.byteora.kyra.core.runtime.RuntimeTypes;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public final class EnumSupport {

    /**
     * Caches the resolved {@code IEnum<V>} value type per enum class. The value type is fixed for a
     * given class, so we avoid repeating the {@code getGenericInterfaces()} reflection scan on every
     * row read (ORM) or JSON value decode.
     */
    private static final ClassValue<Type> VALUE_TYPES = new ClassValue<>() {
        @Override
        protected Type computeValue(Class<?> type) {
            return resolveValueType(type);
        }
    };

    // getEnumConstants() clones the array. Keep one private copy per enum, but read
    // getValue() at lookup time: codes may be arrays or other non-hashable values.
    private static final ClassValue<Object[]> CONSTANTS = new ClassValue<>() {
        @Override
        protected Object[] computeValue(Class<?> type) {
            Object[] constants = type.getEnumConstants();
            if (constants == null || constants.length == 0) {
                throw new IllegalArgumentException("Enum " + type.getName() + " has no constants");
            }
            return constants;
        }
    };

    private EnumSupport() {
    }

    public static boolean isIEnum(Class<?> type) {
        return type != null && type.isEnum() && IEnum.class.isAssignableFrom(type);
    }

    public static Object toValue(Object enumConstant) {
        return ((IEnum<?>) enumConstant).getValue();
    }

    public static Type valueType(Class<?> enumClass) {
        return VALUE_TYPES.get(enumClass);
    }

    private static Type resolveValueType(Class<?> enumClass) {
        // Walk the whole interface hierarchy, not just the directly declared interfaces: an enum may
        // reach IEnum through an intermediate interface (e.g. SelectEnums<T> extends IEnum<T>, then
        // XxEnum implements SelectEnums<Integer>). Type arguments are threaded down each level so the
        // binding declared at the enum (T -> Integer) resolves IEnum's V. The superclass loop also
        // covers enum constants with bodies, whose runtime class is an anonymous Enum subclass.
        for (Class<?> current = enumClass; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Type genericInterface : current.getGenericInterfaces()) {
                Type found = findIEnumValueType(genericInterface, Map.of());
                if (found != null) {
                    return normalize(found);
                }
            }
        }
        return Object.class;
    }

    private static Type findIEnumValueType(Type type, Map<TypeVariable<?>, Type> inherited) {
        Class<?> raw;
        Type[] actualArguments;
        if (type instanceof ParameterizedType parameterizedType) {
            raw = (Class<?>) parameterizedType.getRawType();
            actualArguments = parameterizedType.getActualTypeArguments();
        } else if (type instanceof Class<?> rawClass) {
            raw = rawClass;
            actualArguments = null;
        } else {
            return null;
        }
        if (raw == IEnum.class) {
            return actualArguments != null && actualArguments.length == 1
                    ? resolveArgument(actualArguments[0], inherited)
                    : Object.class;
        }
        if (!IEnum.class.isAssignableFrom(raw)) {
            return null;
        }
        Map<TypeVariable<?>, Type> bindings = bindings(raw, actualArguments, inherited);
        for (Type superInterface : raw.getGenericInterfaces()) {
            Type found = findIEnumValueType(superInterface, bindings);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Map<TypeVariable<?>, Type> bindings(Class<?> raw, Type[] actualArguments,
                                                       Map<TypeVariable<?>, Type> inherited) {
        TypeVariable<?>[] parameters = raw.getTypeParameters();
        if (actualArguments == null || parameters.length == 0) {
            return Map.of();
        }
        Map<TypeVariable<?>, Type> bindings = new HashMap<>();
        for (int i = 0; i < parameters.length && i < actualArguments.length; i++) {
            bindings.put(parameters[i], resolveArgument(actualArguments[i], inherited));
        }
        return bindings;
    }

    private static Type resolveArgument(Type argument, Map<TypeVariable<?>, Type> inherited) {
        if (inherited.isEmpty()) return argument;
        if (argument instanceof TypeVariable<?> variable) {
            return inherited.getOrDefault(variable, variable);
        }
        // An intermediate interface can encode its T inside the value, e.g. IEnum<List<T>>.
        if (argument instanceof ParameterizedType type) {
            return RuntimeTypes.parameterized((Class<?>) type.getRawType(),
                    resolveArgument(type.getOwnerType(), inherited),
                    resolveArguments(type.getActualTypeArguments(), inherited));
        }
        if (argument instanceof WildcardType wildcard) {
            return RuntimeTypes.wildcard(resolveArguments(wildcard.getUpperBounds(), inherited),
                    resolveArguments(wildcard.getLowerBounds(), inherited));
        }
        if (argument instanceof GenericArrayType array) {
            Type component = resolveArgument(array.getGenericComponentType(), inherited);
            return component instanceof Class<?> raw ? raw.arrayType() : RuntimeTypes.array(component);
        }
        return argument;
    }

    private static Type[] resolveArguments(Type[] arguments, Map<TypeVariable<?>, Type> inherited) {
        for (int i = 0; i < arguments.length; i++) {
            arguments[i] = resolveArgument(arguments[i], inherited);
        }
        return arguments;
    }

    private static Type normalize(Type type) {
        if (type instanceof Class<?> || type instanceof ParameterizedType || type instanceof GenericArrayType) {
            return type;
        }
        if (type instanceof TypeVariable<?> variable) {
            Type[] bounds = variable.getBounds();
            return bounds.length > 0 ? normalize(bounds[0]) : Object.class;
        }
        return Object.class;
    }

    public static <E extends Enum<E>> E parse(Class<E> enumType, Object value) {
        for (Object constant : CONSTANTS.get(enumType)) {
            if (Objects.deepEquals(toValue(constant), value)) {
                return enumType.cast(constant);
            }
        }
        throw new IllegalArgumentException("No " + enumType.getSimpleName() + " constant matches value: " + value);
    }
}

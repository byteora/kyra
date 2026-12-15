package org.byteora.kyra.json;

import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.*;

import static org.byteora.kyra.json.JsonMetadata.ClassPlan;

/** Per-object bindings shared by the reader and writer. Null children still reserve their names. */
final class FlattenLayout {
    final Node root;
    private final Map<String, Field> fields = new HashMap<>();
    private final List<Dynamic> maps = new ArrayList<>();
    private final List<String> unresolvedPrefixes = new ArrayList<>();

    record Field(Node node, int index) {}

    record Dynamic(String prefix, Type valueType, Map<String, Object> values, Map<?, ?> source) {}

    static final class Node {
        final ClassPlan plan;
        final Map<TypeVariable<?>, Type> variables;
        final String prefix;
        final Object source;
        // Reader: decoded values and child nodes. Writer: snapshots of flattened maps and children.
        final Object[] values;
        final boolean[] present;

        Node(ClassPlan plan, Map<TypeVariable<?>, Type> variables, String prefix, Object source, boolean reading) {
            this.plan = plan;
            this.variables = variables;
            this.prefix = prefix;
            this.source = source;
            values = new Object[plan.jsonNames().length];
            present = reading ? new boolean[values.length] : null;
        }
    }

    FlattenLayout(JsonMetadata metadata, ClassPlan plan, Map<TypeVariable<?>, Type> variables,
                  Type type, Object source) {
        boolean reading = source == null;
        root = new Node(plan, variables, "", source, reading);
        collect(metadata, root, type, reading, new HashSet<>());
        maps.sort(Comparator.comparingInt((Dynamic map) -> map.prefix().length()).reversed());
    }

    Field field(String name) {
        return fields.get(name);
    }

    Dynamic matchMap(String name) {
        for (Dynamic map : maps) {
            if (name.startsWith(map.prefix())) {
                return map;
            }
        }
        return null;
    }

    void checkMapKey(Dynamic owner, String name) {
        if (fields.containsKey(name) || matchMap(name) != owner) {
            throw new JsonException("Ambiguous @Flatten map key '" + name
                    + "': it would be read into a different field. Use a distinct prefix.");
        }
        for (String prefix : unresolvedPrefixes) {
            if (name.startsWith(prefix)) {
                throw new JsonException("Cannot disambiguate @Flatten map key '" + name
                        + "' from a null child with erased type. Use a distinct prefix.");
            }
        }
    }

    private void collect(JsonMetadata metadata, Node node, Type type, boolean reading, Set<Type> ancestors) {
        if (!ancestors.add(type)) {
            throw new JsonException("Recursive @Flatten type: " + type.getTypeName());
        }
        ClassPlan plan = node.plan;
        plan.plainByName().forEach((name, index) -> {
            String key = node.prefix + name;
            if (fields.putIfAbsent(key, new Field(node, index)) != null) {
                throw new JsonException("Ambiguous @Flatten property '" + key + "'");
            }
        });
        for (int i = 0; i < node.values.length; i++) {
            String nested = plan.flattenPrefixes()[i];
            if (nested == null) {
                continue;
            }
            String prefix = node.prefix + nested;
            Type fieldType = Types.resolve(reading ? plan.inputType(i) : plan.fieldTypes()[i], node.variables);
            Class<?> raw = Types.rawType(fieldType);
            Object source = node.source == null ? null : plan.reflector().get(node.source, i);
            if (Map.class.isAssignableFrom(raw) || source instanceof Map<?, ?>) {
                for (Dynamic map : maps) {
                    if (map.prefix().equals(prefix)) {
                        throw new JsonException("Ambiguous @Flatten map prefix '" + prefix + "'");
                    }
                }
                Map<String, Object> values = reading ? JsonValueReader.newMap(fieldType) : null;
                Dynamic map = new Dynamic(prefix, Types.mapValueType(fieldType), values, (Map<?, ?>) source);
                maps.add(map);
                node.values[i] = reading ? values : map;
                continue;
            }
            if (source != null && source.getClass() != raw) {
                raw = source.getClass();
                fieldType = raw;
            }
            if (raw == Object.class) {
                // An erased null child may claim any name under its prefix when read with a TypeRef.
                if (!reading) {
                    unresolvedPrefixes.add(prefix);
                    continue;
                }
                throw new JsonException("Cannot flatten field '" + plan.jsonNames()[i]
                        + "': provide a TypeRef so the generic type can be resolved.");
            }
            ClassPlan childPlan = metadata.classPlan(raw);
            Node child = new Node(childPlan, fieldType == raw ? childPlan.rawTypeVariables()
                    : Types.typeVariables(fieldType), prefix, source, reading);
            node.values[i] = child;
            collect(metadata, child, fieldType, reading, ancestors);
        }
        ancestors.remove(type);
    }
}

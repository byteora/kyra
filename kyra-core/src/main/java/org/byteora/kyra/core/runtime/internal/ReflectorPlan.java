package org.byteora.kyra.core.runtime.internal;

import org.byteora.kyra.core.runtime.FieldInfo;
import org.byteora.kyra.core.runtime.ParameterInfo;
import org.byteora.kyra.core.runtime.Reflector;

import java.lang.ref.WeakReference;
import java.util.Objects;

/**
 * Shared structural metadata only. Column naming, generic specialization and JSON handlers
 * belong to the respective consumers, not to the global class cache.
 */
public final class ReflectorPlan {
    private static final class Slot {
        volatile ReflectorPlan plan;
    }

    private static final ClassValue<Slot> SLOTS = new ClassValue<>() {
        @Override protected Slot computeValue(Class<?> type) {
            return new Slot();
        }
    };

    private final WeakReference<Reflector<?>> owner;
    private final String[] names;
    private final FieldInfo[] fields;
    private final ParameterInfo[] parameters;

    private ReflectorPlan(Reflector<?> reflector) {
        owner = new WeakReference<>(reflector);
        names = reflector.getFields().clone();
        fields = new FieldInfo[names.length];
        for (int i = 0; i < names.length; i++) fields[i] = reflector.getField(i);
        var info = reflector.getClassInfo();
        parameters = info == null || info.params() == null ? Reflector.NO_PARAMS : info.params().clone();
    }

    public static ReflectorPlan resolve(Class<?> type, Reflector<?> reflector) {
        Objects.requireNonNull(reflector, "reflector");
        Slot slot = SLOTS.get(type);
        var current = slot.plan;
        if (current != null && current.owner.refersTo(reflector)) return current;
        // A replacement can race this build. Readers always verify identity before reuse.
        var built = new ReflectorPlan(reflector);
        slot.plan = built;
        return built;
    }

    public int size() { return names.length; }
    public String name(int index) { return names[index]; }
    public FieldInfo field(int index) { return fields[index]; }
    public ParameterInfo[] parameters() { return parameters.clone(); }
}

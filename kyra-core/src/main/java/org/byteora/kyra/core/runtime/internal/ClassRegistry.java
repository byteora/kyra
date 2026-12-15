package org.byteora.kyra.core.runtime.internal;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.function.IntFunction;

/**
 * Shared storage for Kyra's read-mostly registries. The installation flag and all
 * indexes belong to the same immutable snapshot, including across a concurrent clear.
 * Only writers and readers waiting for initial installation take the monitor.
 *
 * <p>Installers must register synchronously on the calling thread. Other writers
 * wait until the batch completes. Reentrant reads see the last published snapshot;
 * reentrant clear or explicit installation is rejected. A failed batch publishes
 * nothing, so a failed first installation is retried on the next read.
 */
public final class ClassRegistry<V> {
    private final IntFunction<V[]> newValues;
    private final boolean indexNames;
    private final Runnable install;
    private final Snapshot<V> empty;
    private volatile Snapshot<V> snapshot;
    // Guarded by this. Only reentrant register calls can observe a non-null batch.
    private LinkedHashMap<Class<?>, V> batch;

    public ClassRegistry(IntFunction<V[]> newValues, boolean indexNames, Runnable install) {
        this.newValues = newValues;
        this.indexNames = indexNames;
        this.install = install;
        this.empty = build(new Class<?>[0], newValues.apply(0), false);
        this.snapshot = empty;
    }

    public synchronized void register(Class<?> type, V value) {
        if (batch != null) {
            batch.put(type, value);
            return;
        }
        Snapshot<V> current = snapshot;
        int index = current.indexOf(type);
        if (index >= 0) {
            V[] values = current.values.clone();
            values[index] = value;
            snapshot = new Snapshot<>(current.types, values, current.classSlots, current.nameSlots, current.installed);
            return;
        }
        int size = current.types.length;
        Class<?>[] types = Arrays.copyOf(current.types, size + 1);
        V[] values = Arrays.copyOf(current.values, size + 1);
        types[size] = type;
        values[size] = value;
        snapshot = build(types, values, current.installed);
    }

    public synchronized void clear() {
        if (batch != null) {
            throw new IllegalStateException("Cannot clear a registry during installation");
        }
        snapshot = empty;
    }

    public synchronized void installAll() {
        if (batch != null) {
            throw new IllegalStateException("Recursive registry installation");
        }
        Snapshot<V> current = snapshot;
        batch = LinkedHashMap.newLinkedHashMap(current.types.length);
        try {
            // First registration fixes the index, last registration supplies the value.
            for (int i = 0; i < current.types.length; i++) {
                batch.put(current.types[i], current.values[i]);
            }
            install.run();
            Class<?>[] types = batch.keySet().toArray(new Class<?>[batch.size()]);
            V[] values = batch.values().toArray(newValues.apply(batch.size()));
            snapshot = build(types, values, true);
        } finally {
            batch = null;
        }
    }

    private Snapshot<V> current() {
        Snapshot<V> current = snapshot;
        if (current.installed) {
            return current;
        }
        synchronized (this) {
            if (!snapshot.installed && batch == null) {
                installAll();
            }
            return snapshot;
        }
    }

    public V get(Class<?> type) {
        Snapshot<V> current = current();
        return current.valueAt(current.indexOf(type));
    }

    public V get(String name) {
        Snapshot<V> current = current();
        return current.valueAt(current.indexOf(name));
    }

    public V get(int index) {
        return current().valueAt(index);
    }

    public int indexOf(Class<?> type) {
        return current().indexOf(type);
    }

    public int size() {
        return current().types.length;
    }

    private Snapshot<V> build(Class<?>[] types, V[] values, boolean installed) {
        int target = Math.max(2, (int) (types.length / 0.6f) + 1);
        int capacity = Integer.highestOneBit(target - 1) << 1;
        int[] classSlots = new int[capacity];
        int[] nameSlots = indexNames ? new int[capacity] : null;
        for (int i = 0; i < types.length; i++) {
            insert(classSlots, System.identityHashCode(types[i]), i);
            if (indexNames) {
                insert(nameSlots, types[i].getName().hashCode(), i);
            }
        }
        return new Snapshot<>(types, values, classSlots, nameSlots, installed);
    }

    // Slots store index + 1, leaving zero for empty. Both indexes share the type array.
    private static void insert(int[] slots, int hash, int index) {
        int mask = slots.length - 1;
        int slot = spread(hash) & mask;
        while (slots[slot] != 0) {
            slot = (slot + 1) & mask;
        }
        slots[slot] = index + 1;
    }

    private static int spread(int hash) {
        return hash ^ (hash >>> 16);
    }

    private record Snapshot<V>(Class<?>[] types, V[] values, int[] classSlots, int[] nameSlots, boolean installed) {
        V valueAt(int index) {
            return index < 0 || index >= values.length ? null : values[index];
        }

        int indexOf(Class<?> type) {
            int mask = classSlots.length - 1;
            int slot = spread(System.identityHashCode(type)) & mask;
            while (classSlots[slot] != 0) {
                int index = classSlots[slot] - 1;
                if (types[index] == type) {
                    return index;
                }
                slot = (slot + 1) & mask;
            }
            return -1;
        }

        int indexOf(String name) {
            if (nameSlots == null) {
                return -1;
            }
            int mask = nameSlots.length - 1;
            int slot = spread(name.hashCode()) & mask;
            while (nameSlots[slot] != 0) {
                int index = nameSlots[slot] - 1;
                if (types[index].getName().equals(name)) {
                    return index;
                }
                slot = (slot + 1) & mask;
            }
            return -1;
        }
    }
}

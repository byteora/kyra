package org.byteora.kyra.orm.query;

import org.byteora.kyra.core.runtime.internal.ClassRegistry;
import org.byteora.kyra.orm.runtime.SqlExecutorException;

import java.util.Objects;
import java.util.ServiceLoader;

/**
 * Registry of {@link Table} instances keyed by Java type.
 *
 * <p>The first read runs {@link TableInstaller} services, including after
 * {@link #clear()}. Indexes follow first registration order; later registrations
 * replace the value in place. Lookups use one immutable snapshot and are
 * lock-free after initialization.
 */
public final class Tables {
    private static final ClassRegistry<Table<?>> REGISTRY =
            new ClassRegistry<>(Table<?>[]::new, false, Tables::installServices);
    private static TableInstaller[] installers;

    private Tables() {
    }

    public static <T> void register(Class<T> type, Table<? extends T> table) {
        REGISTRY.register(Objects.requireNonNull(type, "type"), Objects.requireNonNull(table, "table"));
    }

    @SuppressWarnings("unchecked")
    public static <T> Table<T> get(Class<T> type) {
        Table<?> table = REGISTRY.get(Objects.requireNonNull(type, "type"));
        if (table == null) {
            throw new SqlExecutorException("No Table registered for type: " + type.getName());
        }
        return (Table<T>) table;
    }

    public static int indexOf(Class<?> type) {
        return REGISTRY.indexOf(Objects.requireNonNull(type, "type"));
    }

    public static int size() {
        return REGISTRY.size();
    }

    public static void clear() {
        REGISTRY.clear();
    }

    /**
     * Runs all services again, serializing writers and publishing once on success.
     * Initial readers wait; during reinstallation readers see the previous snapshot.
     * Failures propagate without changing the snapshot or its installation status.
     * Installers must register on this thread; reentrant reads see the previous snapshot
     * and reentrant clear/installAll calls throw {@link IllegalStateException}.
     */
    public static void installAll() {
        REGISTRY.installAll();
    }

    private static void installServices() {
        if (installers == null) {
            installers = ServiceLoader.load(TableInstaller.class).stream()
                    .map(ServiceLoader.Provider::get)
                    .toArray(TableInstaller[]::new);
        }
        for (TableInstaller installer : installers) {
            installer.install();
        }
    }
}

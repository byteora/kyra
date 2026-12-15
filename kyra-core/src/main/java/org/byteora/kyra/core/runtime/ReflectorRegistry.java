package org.byteora.kyra.core.runtime;

import org.byteora.kyra.core.runtime.internal.ClassRegistry;

import java.util.Objects;
import java.util.ServiceLoader;

/**
 * Registry of {@link Reflector} instances keyed by Java type.
 *
 * <p>The first read runs {@link ReflectorInstaller} services, including after
 * {@link #clear()}. Indexes follow first registration order; later registrations
 * replace the value in place. Class, name and index lookups use one immutable
 * snapshot and are lock-free after initialization.
 */
public final class ReflectorRegistry {
    private static final ClassRegistry<Reflector<?>> REGISTRY =
            new ClassRegistry<>(Reflector<?>[]::new, true, ReflectorRegistry::installServices);
    private static ReflectorInstaller[] installers;

    private ReflectorRegistry() {
    }

    public static <T> void register(Class<T> type, Reflector<? extends T> reflector) {
        REGISTRY.register(Objects.requireNonNull(type, "type"), Objects.requireNonNull(reflector, "reflector"));
    }

    public static void clear() {
        REGISTRY.clear();
    }

    @SuppressWarnings("unchecked")
    public static <T> Reflector<T> get(Class<T> type) {
        return (Reflector<T>) REGISTRY.get(Objects.requireNonNull(type, "type"));
    }

    public static Reflector<?> get(String className) {
        return REGISTRY.get(Objects.requireNonNull(className, "className"));
    }

    public static Reflector<?> get(int index) {
        return REGISTRY.get(index);
    }

    public static int indexOf(Class<?> type) {
        return REGISTRY.indexOf(Objects.requireNonNull(type, "type"));
    }

    public static int size() {
        return REGISTRY.size();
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
            installers = ServiceLoader.load(ReflectorInstaller.class).stream()
                    .map(ServiceLoader.Provider::get)
                    .toArray(ReflectorInstaller[]::new);
        }
        for (ReflectorInstaller installer : installers) {
            installer.install();
        }
    }
}

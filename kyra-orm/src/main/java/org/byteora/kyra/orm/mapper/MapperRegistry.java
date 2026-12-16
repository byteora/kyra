package org.byteora.kyra.orm.mapper;

import org.byteora.kyra.orm.runtime.SqlExecutor;
import org.byteora.kyra.orm.runtime.SqlExecutorException;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;

/** Immutable index scoped to the caller's class loader. Keep one per application. */
public final class MapperRegistry {
    private final Map<Class<?>, MapperFactory> factories;

    public MapperRegistry(Iterable<? extends MapperFactory> providers) {
        var entries = new LinkedHashMap<Class<?>, MapperFactory>();
        for (MapperFactory factory : providers) {
            Class<?> type = factory.mapperType();
            if (!type.isInterface() || !type.isAssignableFrom(factory.implementationType())) {
                throw new SqlExecutorException("Invalid mapper implementation for " + type.getName());
            }
            MapperFactory previous = entries.putIfAbsent(type, factory);
            if (previous != null && previous.implementationType() != factory.implementationType()) {
                throw new SqlExecutorException("Conflicting implementations for " + type.getName() + ": "
                        + previous.implementationType().getName() + " and " + factory.implementationType().getName());
            }
        }
        factories = Collections.unmodifiableMap(entries);
    }

    public static MapperRegistry load() {
        return load(Thread.currentThread().getContextClassLoader());
    }

    public static MapperRegistry load(ClassLoader loader) {
        return new MapperRegistry(ServiceLoader.load(MapperFactory.class, loader));
    }

    public Collection<MapperFactory> factories() {
        return factories.values();
    }

    public MapperFactory factory(Class<?> mapperType) {
        MapperFactory factory = factories.get(Objects.requireNonNull(mapperType, "mapperType"));
        if (factory == null) throw new SqlExecutorException("No generated mapper for " + mapperType.getName());
        return factory;
    }

    public <M> M create(Class<M> mapperType, SqlExecutor executor) {
        return mapperType.cast(factory(mapperType).create(Objects.requireNonNull(executor, "executor")));
    }
}

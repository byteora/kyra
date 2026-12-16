package com.example.simple;

import com.example.simple.entity.User;
import com.example.simple.mapper.MixedUserMapper;
import com.example.simple.mapper.PairUserMapper;
import com.example.simple.mapper.PlainUserMapper;
import com.example.simple.mapper.UserMapper;
import com.example.simple.support.NoopSqlExecutor;
import org.byteora.kyra.orm.mapper.MapperFactory;
import org.byteora.kyra.orm.mapper.MapperRegistry;
import org.byteora.kyra.orm.runtime.SqlExecutor;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MapperRegistryTest {
    @Test
    void mergingProviderListsDeduplicatesIdenticalBindingsAndRejectsConflicts() {
        record Binding(Class<?> implementationType) implements MapperFactory {
            public Class<?> mapperType() { return Runnable.class; }
            public Object create(SqlExecutor executor) { throw new UnsupportedOperationException(); }
        }
        var a = new Binding(Thread.class);
        var b = new Binding(java.util.concurrent.FutureTask.class);
        var generated = MapperRegistry.load().factory(PlainUserMapper.class);
        assertEquals(2, new MapperRegistry(java.util.List.of(a, generated, a)).factories().size());
        assertThrows(SqlExecutorException.class, () -> new MapperRegistry(java.util.List.of(a, b)));
    }

    @Test
    void generatedFactoriesCoverXmlAndInheritedCapabilities() {
        var registry = MapperRegistry.load();
        var executor = new NoopSqlExecutor();
        for (var type : java.util.List.of(UserMapper.class, PlainUserMapper.class, MixedUserMapper.class)) {
            var factory = registry.factory(type);
            assertEquals(User.class, factory.entityType());
            assertEquals(User.class, factory.table().orElseThrow().type());
            assertEquals(factory.implementationType(), registry.create(type, executor).getClass());
            assertNotSame(registry.create(type, executor), registry.create(type, executor));
        }
        assertTrue(registry.factory(PairUserMapper.class).table().isEmpty());
        assertInstanceOf(PairUserMapper.class, registry.create(PairUserMapper.class, executor));
        assertThrows(SqlExecutorException.class, () -> registry.factory(Runnable.class));
        assertThrows(UnsupportedOperationException.class, () -> registry.factories().clear());
    }
}

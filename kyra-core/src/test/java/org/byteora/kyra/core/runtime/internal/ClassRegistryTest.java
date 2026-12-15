package org.byteora.kyra.core.runtime.internal;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassRegistryTest {
    private Runnable installer;
    private final ClassRegistry<String> registry = new ClassRegistry<>(String[]::new, true, () -> installer.run());

    @Test
    void buildsOneValueArrayForTheWholeBatch() {
        var allocations = new ArrayList<Integer>();
        var large = new ClassRegistry<String>(size -> {
            allocations.add(size);
            return new String[size];
        }, true, () -> installer.run());
        allocations.clear();
        installer = () -> {
            Class<?> type = String.class;
            for (int i = 0; i < 200; i++) {
                large.register(type, type.getName());
                type = type.arrayType();
            }
        };
        assertEquals(200, large.size());
        assertEquals(List.of(200), allocations);
        Class<?> type = String.class;
        for (int i = 0; i < 200; i++) {
            assertEquals(i, large.indexOf(type));
            assertEquals(type.getName(), large.get(type.getName()));
            type = type.arrayType();
        }
    }

    @Test
    void mergesDuplicatesInOrderAndResolvesCollidingNames() {
        assertEquals(Aa.class.getName().hashCode(), BB.class.getName().hashCode());
        registry.register(String.class, "manual");
        installer = () -> {
            registry.register(Aa.class, "first");
            registry.register(BB.class, "second");
            registry.register(Aa.class, "last");
            assertEquals(1, registry.size());
            assertNull(registry.get(Aa.class));
            assertThrows(IllegalStateException.class, registry::clear);
            assertThrows(IllegalStateException.class, registry::installAll);
        };
        assertEquals(3, registry.size());
        assertEquals("manual", registry.get(0));
        assertEquals("last", registry.get(1));
        assertEquals("last", registry.get(Aa.class.getName()));
        assertEquals("second", registry.get(BB.class.getName()));
        assertEquals(2, registry.indexOf(BB.class));
    }

    @Test
    void failuresRollBackAndOnlyFailedInitialInstallationIsRetriedByReads() {
        registry.register(String.class, "manual");
        var failure = new IllegalStateException("installer failed");
        Runnable failing = () -> {
            registry.register(String.class, "replacement");
            registry.register(Integer.class, "partial");
            throw failure;
        };
        installer = failing;
        assertSame(failure, assertThrows(IllegalStateException.class, registry::size));
        installer = () -> registry.register(Boolean.class, "complete");
        assertEquals(2, registry.size());
        assertEquals("manual", registry.get(0));
        assertEquals("complete", registry.get(1));
        assertNull(registry.get(Integer.class));

        installer = failing;
        assertSame(failure, assertThrows(IllegalStateException.class, registry::installAll));
        assertEquals("manual", registry.get(String.class));
        assertEquals(-1, registry.indexOf(Integer.class));
    }

    @Test
    void concurrentFirstReadsInstallOnce() throws Exception {
        var calls = new AtomicInteger();
        var ready = new CountDownLatch(8);
        installer = () -> {
            calls.incrementAndGet();
            registry.register(Integer.class, "first");
            registry.register(String.class, "last");
        };
        try (var pool = Executors.newFixedThreadPool(8)) {
            var results = new ArrayList<Future<String>>();
            for (int i = 0; i < 8; i++) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(ready.await(5, TimeUnit.SECONDS));
                    return registry.get(String.class);
                }));
            }
            for (var result : results) {
                assertEquals("last", result.get(10, TimeUnit.SECONDS));
            }
        }
        assertEquals(1, calls.get());
    }

    @Test
    void readersSeeOldSnapshotWithoutWaitingForReinstallationAndManualWritesSurvive() throws Exception {
        installer = () -> registry.register(String.class, "before");
        registry.installAll();
        var staged = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        installer = () -> {
            registry.register(String.class, "after");
            registry.register(Integer.class, "new");
            staged.countDown();
            try {
                assertTrue(resume.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException ex) {
                throw new AssertionError(ex);
            }
        };
        try (var pool = Executors.newFixedThreadPool(3)) {
            var install = pool.submit(registry::installAll);
            assertTrue(staged.await(5, TimeUnit.SECONDS));
            var write = pool.submit(() -> registry.register(Boolean.class, "manual"));
            try {
                pool.submit(() -> {
                    assertEquals(1, registry.size());
                    assertEquals("before", registry.get(0));
                    assertNull(registry.get(Integer.class));
                }).get(5, TimeUnit.SECONDS);
            } finally {
                resume.countDown();
            }
            install.get(5, TimeUnit.SECONDS);
            write.get(5, TimeUnit.SECONDS);
        }
        assertEquals("after", registry.get(0));
        assertEquals("new", registry.get(1));
        assertEquals("manual", registry.get(2));
    }

    private static class Aa {}
    private static class BB {}
}

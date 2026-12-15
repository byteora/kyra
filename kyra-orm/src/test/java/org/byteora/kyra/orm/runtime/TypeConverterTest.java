package org.byteora.kyra.orm.runtime;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TypeConverterTest {
    @Test
    void conversionFailureDoesNotRereadAForwardOnlyColumn() {
        var reads = new AtomicInteger();
        var original = new IllegalArgumentException("unsupported representation");
        ResultSet row = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ResultSet.class}, (proxy, method, args) -> {
                    if (reads.incrementAndGet() > 1) throw new SQLException("column already consumed");
                    throw original;
                });
        var failure = assertThrows(SqlExecutorException.class,
                () -> new TypeConverter().cast(row, 1, int.class, "ITEM_COUNT", "itemCount"));
        assertSame(original, failure.getCause());
        assertTrue(failure.getMessage().contains("column 'ITEM_COUNT' to field 'itemCount'"));
        assertEquals(1, reads.get());
    }

    @Test
    void concurrentRegistrationsRemainVisibleUntilCleared() throws Exception {
        var checks = new AtomicInteger();
        var registry = new TypeConverter();
        var observer = new CustomTypeConverter() {
            @Override public boolean supports(Class<?> type) {
                checks.incrementAndGet();
                return false;
            }
            @Override public <T> T columnToField(ResultSet row, int index, Class<T> type) {
                throw new AssertionError();
            }
            @Override public Object fieldToColumn(Object value) { throw new AssertionError(); }
        };
        int writers = 8;
        int registrations = 100;
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(writers)) {
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < writers; i++) {
                tasks.add(pool.submit(() -> {
                    start.await();
                    for (int j = 0; j < registrations; j++) registry.register(observer);
                    return null;
                }));
            }
            start.countDown();
            for (var task : tasks) task.get();
        }
        assertEquals(42, registry.fieldToColumn(42));
        assertEquals(writers * registrations, checks.get());
        registry.clearCustomConverters();
        checks.set(0);
        assertEquals(42, registry.fieldToColumn(42));
        assertEquals(0, checks.get());
    }
}

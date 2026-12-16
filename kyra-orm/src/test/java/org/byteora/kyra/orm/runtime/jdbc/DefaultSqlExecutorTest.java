package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.core.TypeRef;
import org.byteora.kyra.orm.query.Column;
import org.byteora.kyra.orm.query.DSLContext;
import org.byteora.kyra.orm.query.Functions;
import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.runtime.CustomTypeConverter;
import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.SqlConfiguration;
import org.byteora.kyra.orm.runtime.SqlExecutionContext;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.SqlRequest;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class DefaultSqlExecutorTest {
    private final JdbcConnectionPool pool = JdbcConnectionPool.create("jdbc:h2:mem:" + UUID.randomUUID(), "sa", "");
    private final DefaultSqlExecutor executor = new DefaultSqlExecutor(pool);
    private final DSLContext dsl = new DSLContext(executor);
    private final Table<Integer> orders = new Table<>(Integer.class, "orders") {
        @Override public Column<Integer, Integer> idColumn() { return column("id", Integer.class); }
        @Override public String fieldName(String column) { return column; }
        @Override public String columnName(String field) { return field; }
    };
    private final List<Integer> fetchSizes = new ArrayList<>();
    private ResultSet lastResultSet;
    private Statement lastStatement;

    @BeforeEach
    void setup() {
        executor.setDbType(DbType.H2);
        executor.update("create table orders(id int primary key, region int, cost int)", null);
        executor.update("insert into orders values (1, 42, 0), (2, 7, 0), (3, 42, 0)", null);
        executor.getTypeConverter().register(new CustomTypeConverter() {
            @Override public boolean supports(Class<?> type) { return type == Integer.class; }
            @Override public Object fieldToColumn(Object value) { return value; }

            @Override
            public <T> T columnToField(ResultSet rs, int index, Class<T> type) {
                try {
                    lastResultSet = rs;
                    lastStatement = rs.getStatement();
                    fetchSizes.add(lastStatement.getFetchSize());
                    return rs.getObject(index, type);
                } catch (SQLException ex) {
                    throw new AssertionError(ex);
                }
            }
        });
    }

    @AfterEach
    void close() {
        int active = pool.getActiveConnections();
        pool.dispose();
        assertEquals(0, active);
    }

    @Test
    @SuppressWarnings("deprecation")
    void configurationAndInterceptorSnapshotsAreIsolated() {
        var config = SqlConfiguration.defaults().withDbType(DbType.H2).withWriteBatchSize(4);
        var configured = new DefaultSqlExecutor(pool, config);
        configured.setWriteBatchSize(8);
        assertEquals(4, config.writeBatchSize());
        assertEquals(8, configured.configuration().writeBatchSize());
        assertThrows(IllegalArgumentException.class, () -> configured.setWriteBatchSize(0));
        assertEquals(8, configured.writeBatchSize());
        var calls = new ArrayList<String>();
        configured.addInterceptor((context, request) -> {
            calls.add("first");
            configured.getInterceptors().clear();
            request.argsView()[0] = 99;
            return request;
        }, (context, request) -> {
            calls.add("second");
            assertEquals(1, request.argCount());
            assertEquals(2, request.arg(0));
            return request;
        });
        for (int i = 0; i < 2; i++) {
            assertEquals(2, configured.selectOne("select id from orders where id=?", new Object[]{2}, Integer.class));
        }
        assertEquals(List.of("first", "second"), calls);
    }

    @Test
    void localTransactionReusesOneConnectionAndDoesNotLeakAfterFailure() {
        executor.setDbType(null);
        var failure = new IllegalArgumentException("cancel");
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> executor.inTransaction(() -> {
            assertEquals(DbType.H2, executor.getDbType());
            executor.update("update orders set cost=10 where id=1", null);
            assertEquals(10, executor.selectOne("select cost from orders where id=1", null, Integer.class));
            dsl.from(orders).forEach(id -> assertEquals(1, pool.getActiveConnections()));
            assertThrows(IllegalStateException.class, () -> executor.inTransaction(() -> 42));
            throw failure;
        })));
        assertEquals(0, pool.getActiveConnections());
        assertEquals(0, executor.selectOne("select cost from orders where id=1", null, Integer.class));
        assertEquals(1, executor.inTransaction(() -> executor.update("update orders set cost=5 where id=1", null)));
        assertEquals(5, executor.selectOne("select cost from orders where id=1", null, Integer.class));
    }

    @Test
    void localTransactionBindsGeneratedKeysAndBatchOnTheSameConnection() {
        executor.update("create table books(id bigint generated always as identity, name varchar)", null);
        assertThrows(IllegalStateException.class, () -> executor.inTransaction(() -> {
            var id = executor.updateAndReturnGeneratedKey("insert into books(name) values('first')", null, Long.class);
            assertNotNull(id);
            assertEquals(1, executor.executeOrderedBatch(List.of(
                    new SqlRequest("update books set name=? where id=?", new Object[]{"second", id}))));
            assertEquals("second", executor.selectOne("select name from books", null, String.class));
            throw new IllegalStateException("rollback");
        }));
        assertNull(executor.selectOne("select name from books", null, String.class));
    }

    @Test
    void existsPreservesGroupingAliasesHavingAndInterceptorBindings() {
        var region = orders.columnRef("region").as("area");
        var total = Functions.count().as("n");
        var grouped = dsl.select(Integer.class, region, total).from(orders)
                .where(orders.idColumn().gt(0)).groupBy(region).having(total.gt(1));
        assertEquals(List.of(42), grouped.list());
        assertTrue(grouped.exists());
        var calls = new AtomicInteger();
        executor.addInterceptor((ctx, sql) -> {
            assertEquals("exists", ctx.getStatementId());
            assertTrue(sql.sql().contains("FROM orders"));
            assertArrayEquals(new Object[]{0, 1}, sql.args());
            calls.incrementAndGet();
            return sql.withArgs(new Object[]{1, 1});
        });
        assertFalse(grouped.exists());
        assertEquals(1, calls.get());
    }

    @Test
    void existsTestsRowsNotAggregateValuesAndHonorsTheSelectedWindow() {
        var empty = orders.idColumn().gt(100);
        var aggregate = dsl.select(Long.class, Functions.count()).from(orders).where(empty);
        assertEquals(List.of(0L), aggregate.list());
        assertTrue(aggregate.exists());
        assertTrue(dsl.select(Integer.class, Functions.max(orders.idColumn())).from(orders).where(empty).exists());
        assertFalse(aggregate.limit(1, 2).exists());
        assertFalse(dsl.from(orders).where(empty).exists());
        assertFalse(dsl.from(orders).limit(0).exists());
        assertFalse(dsl.from(orders).limit(3, 2).exists());
        var window = dsl.select(Integer.class, orders.idColumn().as("item")).from(orders)
                .orderBy(orders.idColumn().asc()).limit(1, 2);
        assertTrue(window.exists());
        assertEquals(List.of(2, 3), window.list());
    }

    @Test
    void mapRowsHonorTheRequestedTypeAndKeepNulls() {
        String sql = "select id as \"z\", null as \"a\" from orders where id=1";
        var row = executor.selectOne(sql, null, TreeMap.class);
        assertEquals("a", row.firstKey());
        assertNull(row.get("a"));
        assertEquals(1, row.get("z"));
        assertEquals(row, executor.selectList(sql, null, SortedMap.class).getFirst());
        Map<?, ?> columns = executor.selectOne(sql, null, Map.class);
        assertEquals(List.of("z", "a"), List.copyOf(columns.keySet()));
        assertThrows(SqlExecutorException.class, () ->
                executor.selectList("select id from orders where id=0", null, java.util.WeakHashMap.class));
    }

    @Test
    void typedMapsConvertValuesAndValidateKeysBeforeReadingRows() {
        String sql = "select id as \"id\", null as \"empty\" from orders where id=1";
        Map<String, Long> row = executor.selectOne(sql, null, new TypeRef<Map<String, Long>>() {}.type());
        assertEquals(1L, row.get("id"));
        assertTrue(row.containsKey("empty"));
        assertNull(row.get("empty"));

        Map<String, Object> untyped = executor.selectOne(sql, null, new TypeRef<Map<String, Object>>() {}.type());
        assertEquals(1, untyped.get("id"));
        assertEquals(executor.selectOne(sql, null, Map.class), untyped);
        assertTrue(fetchSizes.isEmpty());

        var integers = new TypeRef<SortedMap<String, Integer>>() {}.type();
        List<SortedMap<String, Integer>> rows = executor.selectList(sql, null, integers);
        assertEquals("empty", rows.getFirst().firstKey());
        assertEquals(2, fetchSizes.size(), "each typed column must use the registered converter");
        assertThrows(SqlExecutorException.class, () -> executor.selectList(
                "select id from orders where id=0", null, new TypeRef<Map<Integer, Long>>() {}.type()));
    }

    @Test
    void primitiveScalarsUseBoxedJdbcTypesAndDefaultOnlyForSqlNull() {
        assertEquals(1, executor.selectOne("select 1", null, int.class));
        assertEquals(0, executor.selectOne("select null", null, int.class));
        assertEquals(2, fetchSizes.size(), "primitive targets should use the Integer converter");
        executor.getTypeConverter().clearCustomConverters();
        assertEquals(List.of(7, 0), executor.selectList("values (7), (null)", null, int.class));
        assertFalse(executor.selectOne("select null", null, boolean.class));
        assertNull(executor.selectOne("select null", null, Integer.class));
        assertNull(executor.selectOne("select 1 where false", null, int.class));
    }

    @Test
    void selectOneMapsAtMostOneRowEvenForLargeResults() {
        assertNull(executor.selectOne("select id from orders where id = 0", null, Integer.class));
        assertEquals(1, executor.selectOne("select id from orders where id = 1", null, Integer.class));
        assertEquals(1, fetchSizes.size());
        assertThrows(SqlExecutorException.class, () -> executor.selectOne(
                "select x from system_range(1, 10000)", null, Integer.class));
        assertEquals(2, fetchSizes.size());
    }

    @Test
    void streamsRowsInOrderWithFinalBindingsAndFetchHint() {
        AtomicInteger interceptions = new AtomicInteger();
        executor.addInterceptor((context, request) -> {
            assertEquals("forEach", context.getStatementId());
            interceptions.incrementAndGet();
            return new SqlRequest(request.sql() + " where region = ? order by id", new Object[]{42});
        });
        var ids = new ArrayList<Integer>();
        dsl.select(Integer.class, orders.idColumn()).from(orders).fetchSize(37).forEach(id -> {
            assertEquals(1, pool.getActiveConnections());
            assertEquals(ids.size() + 1, fetchSizes.size());
            ids.add(id);
        });
        assertEquals(List.of(1, 3), ids);
        assertEquals(List.of(37, 37), fetchSizes);
        assertEquals(1, interceptions.get());
    }

    @Test
    void entityCallbackPropagatesCheckedFailureAndReleasesConnection() {
        assertThrows(IllegalArgumentException.class, () -> dsl.from(orders).fetchSize(0));
        var failure = new IOException("report writer closed");
        assertSame(failure, assertThrows(IOException.class, () ->
                dsl.from(orders).fetchSize(13).forEach(id -> { throw failure; })));
        assertEquals(List.of(13), fetchSizes);
        assertEquals(0, pool.getActiveConnections());
        dsl.from(orders).where(orders.idColumn().eq(0)).forEach(id -> fail("unexpected row"));
    }

    @Test
    void handlerSqlExceptionIsNotAJdbcFailure() throws SQLException {
        var failure = new SQLException("downstream failure");
        assertSame(failure, assertThrows(SQLException.class, () ->
                dsl.from(orders).forEach(id -> { throw failure; })));
        assertEquals(1, fetchSizes.size());
        assertTrue(lastResultSet.isClosed());
        assertTrue(lastStatement.isClosed());
        assertEquals(0, pool.getActiveConnections());

        var jdbcFailure = assertThrows(SqlExecutorException.class, () -> executor.forEach(
                "select 'not an integer'", null, SqlExecutionContext.select(executor), Long.class, 0,
                value -> fail("unexpected row")));
        assertInstanceOf(SQLException.class, jdbcFailure.getCause());
        assertEquals(0, pool.getActiveConnections());
    }

    @Test
    void mismatchedBatchWidthsNeverReuseThePreviousBinding() {
        String sql = "insert into orders(id, cost) values (?, ?)";
        var rows = List.of(new Object[]{4, 30}, new Object[]{5});
        assertThrows(SqlExecutorException.class, () -> executor.executeBatch(sql, rows));
        assertThrows(SqlExecutorException.class, () -> executor.executeBatch(sql,
                java.util.Arrays.asList(new Object[]{4, 30}, null)));
        executor.addInterceptor((ctx, request) -> request);
        assertThrows(SqlExecutorException.class, () -> executor.executeBatch(sql, rows));
        assertThrows(SqlExecutorException.class, () -> executor.executeBatch(
                sql, rows, SqlExecutionContext.update(executor).withoutInterceptors()));
        assertThrows(SqlExecutorException.class, () -> executor.executeOrderedBatch(
                List.of(new SqlRequest(sql, rows.getFirst()), new SqlRequest(sql, rows.getLast()))));
        assertEquals(3, executor.selectOne("select count(*) from orders", null, Integer.class));
        assertArrayEquals(new int[]{1, 1}, executor.executeBatch(sql,
                List.of(new Object[]{4, 30}, new Object[]{5, null})));
        assertNull(executor.selectOne("select cost from orders where id=5", null, Integer.class));
    }

    @Test
    void debugAndErrorLogsDoNotReconvertOrModifyParameters() {
        assertTrue(org.slf4j.LoggerFactory.getLogger(JdbcSqlLog.class).isDebugEnabled());
        record Price(int amount) {}
        var calls = new AtomicInteger();
        executor.getTypeConverter().register(new CustomTypeConverter() {
            @Override public boolean supports(Class<?> type) { return type == Price.class; }
            @Override public <T> T columnToField(ResultSet rs, int index, Class<T> type) { throw new AssertionError(); }
            @Override public Object fieldToColumn(Object value) {
                calls.incrementAndGet();
                return ((Price) value).amount();
            }
        });
        var args = new Object[]{new Price(30)};
        assertEquals(1, executor.update("update orders set cost=? where id=1", args));
        assertEquals(1, calls.get());
        assertEquals(1, executor.selectOne("select id from orders where cost=?", args, Integer.class));
        assertEquals(2, calls.get());
        executor.executeQuery("select id from orders where cost=?", args, rs -> rs.getInt(1));
        assertEquals(3, calls.get());
        executor.executeBatch("update orders set cost=? where id=1", List.of(args, args, args, args));
        assertEquals(7, calls.get());
        executor.update("create table prices(id bigint generated always as identity, cost int unique)", null);
        assertNotNull(executor.updateAndReturnGeneratedKey("insert into prices(cost) values(?)", args, Long.class));
        assertEquals(8, calls.get());
        var error = assertThrows(SqlExecutorException.class, () ->
                executor.update("insert into prices(cost) values(?)", args));
        assertInstanceOf(SQLException.class, error.getCause());
        assertEquals(9, calls.get());
        assertEquals(new Price(30), args[0]);
    }

    @Test
    void debugPreviewBoundsRowsAndValuesAndCannotFailTheStatement() {
        var log = JdbcSqlLog.start("select '?', ?", 512);
        log.nextRow(1)[0] = "O'Reilly";
        log.nextRow(1)[0] = "x".repeat(5000);
        log.nextRow(1)[0] = new byte[10000];
        assertNull(log.nextRow(1));
        assertTrue(log.preview().contains("select '?', 'O''Reilly'"));
        assertTrue(log.preview().contains("(+509 rows)"));
        assertTrue(log.preview().length() < 512);
        var large = JdbcSqlLog.start("select " + "?,".repeat(100), 0);
        java.util.Arrays.fill(large.nextRow(100), "x".repeat(256));
        assertEquals(4096, large.preview().length());
        var broken = JdbcSqlLog.start("select ?", 0);
        broken.nextRow(1)[0] = new Object() {
            @Override public String toString() { throw new IllegalStateException("unprintable"); }
        };
        assertDoesNotThrow(() -> broken.success(null, 1));
    }

    @Test
    void mapProjectionReadsMetadataOnceAndKeepsRowsIndependent() throws SQLException {
        var metadataCalls = new AtomicInteger();
        var mapper = new MapRowMapper<>(Map.class);
        try (var connection = pool.getConnection();
             var statement = connection.createStatement();
             var rs = statement.executeQuery("select id as \"key\", cost as \"val\" from orders order by id")) {
            var counted = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{ResultSet.class}, (proxy, method, args) -> {
                        if (method.getName().equals("getMetaData")) {
                            metadataCalls.incrementAndGet();
                        }
                        return method.invoke(rs, args);
                    });
            List<Map<?, ?>> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(mapper.mapRow(counted));
            }
            assertEquals(1, metadataCalls.get());
            assertEquals(List.of("key", "val"), List.copyOf(rows.getFirst().keySet()));
            assertEquals(1, rows.getFirst().get("key"));
            assertEquals(3, rows.getLast().get("key"));
        }
        var rows = executor.selectList("select id as k, region as k from orders order by id", null, Map.class);
        assertEquals(Map.of("K", 42), rows.getFirst());
        assertEquals(Map.of("K", 7), rows.get(1));
        assertEquals(Map.of("X", 3), executor.selectOne("select 3 as x", null, Map.class));
    }

    @Test
    void batchUsesEachInterceptedSqlAndArgsWithoutReordering() {
        AtomicInteger calls = new AtomicInteger();
        executor.addInterceptor((context, request) -> {
            int call = calls.incrementAndGet();
            Object[] args = request.args();
            if (call == 3) {
                return new SqlRequest("update orders set cost = cost + ? where id = ?", args);
            }
            return new SqlRequest(request.sql() + " and region = ?", new Object[]{(int) args[0] * 2, args[1], 42});
        });
        String sql = "update orders set cost = ? where id = ?";
        int[] rows = executor.executeBatch(sql, List.of(
                new Object[]{10, 1}, new Object[]{20, 2}, new Object[]{5, 1}, new Object[]{30, 1}));
        assertArrayEquals(new int[]{1, 0, 1, 1}, rows);
        assertEquals(4, calls.get());
        var disabled = SqlExecutionContext.update(executor).withoutInterceptors();
        executor.executeBatch(sql, List.<Object[]>of(new Object[]{7, 2}), disabled);
        assertEquals(4, calls.get());
        assertEquals(List.of(60, 7, 0), executor.executeQuery(
                "select cost from orders order by id", null, rs -> rs.getInt(1)));
    }
}

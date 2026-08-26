package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.orm.query.Page;
import org.byteora.kyra.orm.query.Paging;
import org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor;
import org.byteora.kyra.orm.xml.SqlCommandType;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SqlPagingSupportTest {
    private final DefaultSqlPagingSupport pagingSupport = new DefaultSqlPagingSupport();

    @Test
    void buildPageRequestShouldUseLimitOffsetForMySql() {
        SqlRequest request = pagingSupport.buildPageRequest(
                dbTypeExecutor(DbType.MYSQL),
                "select id from user where age >= ?",
                new Object[]{18},
                10,
                20
        );

        assertEquals("select id from user where age >= ? LIMIT ? OFFSET ?", request.sql());
        assertArrayEquals(new Object[]{18, 10, 20}, request.args());
    }

    @Test
    void buildPageRequestShouldUseOffsetFetchForSqlServer() {
        SqlRequest request = pagingSupport.buildPageRequest(
                dbTypeExecutor(DbType.SQLSERVER),
                "select id from user where age >= ?",
                new Object[]{18},
                10,
                20
        );

        assertEquals(
                "select id from user where age >= ? ORDER BY 1 OFFSET ? ROWS FETCH NEXT ? ROWS ONLY",
                request.sql()
        );
        assertArrayEquals(new Object[]{18, 20, 10}, request.args());
    }

    @Test
    void buildCountRequestShouldRewriteSimpleSelectToDirectCount() {
        String sql = "select id, name from user where age >= ? order by id";

        assertEquals(
                "select count(*) from user where age >= ?",
                pagingSupport.buildCountRequest(dbTypeExecutor(DbType.MYSQL), sql, new Object[]{18}).sql()
        );
    }

    @Test
    void buildCountRequestShouldStripOrderByInSubqueryFallback() {
        String sql = "select age, count(*) from user group by age order by age";

        assertEquals(
                "select count(*) from (select age, count(*) from user group by age) _count",
                pagingSupport.buildCountRequest(dbTypeExecutor(DbType.MYSQL), sql, new Object[0]).sql()
        );
    }

    @Test
    void buildCountRequestShouldKeepLimitOffsetTailAfterStrippingOrderBy() {
        String sql = "select distinct name from user order by name limit ? offset ?";

        assertEquals(
                "select count(*) from (select distinct name from user limit ? offset ?) _count",
                pagingSupport.buildCountRequest(dbTypeExecutor(DbType.MYSQL), sql, new Object[]{10, 20}).sql()
        );
    }

    @Test
    void buildCountRequestShouldKeepOrderByWhenItContainsPlaceholder() {
        String sql = "select distinct name from user order by case when name = ? then 0 else 1 end";

        assertEquals(
                "select count(*) from (select distinct name from user order by case when name = ? then 0 else 1 end) _count",
                pagingSupport.buildCountRequest(dbTypeExecutor(DbType.MYSQL), sql, new Object[]{"a"}).sql()
        );
    }

    @Test
    void buildCountRequestShouldRemoveParameterizedSelectColumnsAndTheirArguments() {
        String sql = """
                select case when member_account is null or member_account = ? then account else member_account end as member_account
                from member_transfer
                where operator_id = ?
                order by created_at desc
                """;

        SqlRequest request = pagingSupport.buildCountRequest(
                dbTypeExecutor(DbType.MYSQL),
                sql,
                new Object[]{"", "operator-1"}
        );

        assertEquals(
                "select count(*) from member_transfer where operator_id = ?",
                request.sql()
        );
        assertArrayEquals(new Object[]{"operator-1"}, request.args());
    }

    @Test
    void pageShouldDeriveCountAndPageQueriesFromInterceptedSql() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:paging-interceptor;DB_CLOSE_DELAY=-1");
        try (var connection = dataSource.getConnection();
             var statement = connection.createStatement()) {
            statement.execute("drop table if exists users");
            statement.execute("create table users(id bigint primary key, tenant_id bigint)");
            statement.execute("insert into users values (1, 10), (2, 10), (3, 20)");
        }

        DefaultSqlExecutor executor = new DefaultSqlExecutor(dataSource);
        executor.setDbType(DbType.H2);
        AtomicInteger interceptions = new AtomicInteger();
        executor.addInterceptor((context, request) -> {
            interceptions.incrementAndGet();
            Object[] originalArgs = request.args() == null ? new Object[0] : request.args();
            Object[] finalArgs = Arrays.copyOf(originalArgs, originalArgs.length + 1);
            finalArgs[originalArgs.length] = 10L;
            return new SqlRequest(request.sql() + " where tenant_id = ?", finalArgs);
        });
        SqlExecutionContext context = SqlExecutionContext.builder(SqlCommandType.SELECT)
                .sqlExecutor(executor)
                // This pre-rendered request intentionally lacks the interceptor condition.
                .countRequest(new SqlRequest("select count(*) from users", new Object[0]))
                .build();

        Page<Long> page = pagingSupport.page(
                executor,
                context,
                "select id from users",
                new Object[0],
                Paging.of(1, 10),
                Long.class
        );

        assertEquals(2L, page.total());
        assertEquals(java.util.List.of(1L, 2L), page.records());
        assertEquals(1, interceptions.get());
    }

    private static SqlExecutor dbTypeExecutor(DbType dbType) {
        return new SqlExecutor() {
            @Override
            public DbType getDbType() {
                return dbType;
            }

            @Override
            public SqlPagingSupport getSqlPagingSupport() {
                throw new UnsupportedOperationException();
            }

            @Override
            public SqlGenerator getSqlGenerator() {
                throw new UnsupportedOperationException();
            }

            @Override
            public TypeConverter getTypeConverter() {
                throw new UnsupportedOperationException();
            }

            @Override
            public void setTypeConverter(TypeConverter typeConverter) {
                throw new UnsupportedOperationException();
            }

            @Override
            public IdGenerator getIdGenerator() {
                throw new UnsupportedOperationException();
            }

            @Override
            public void setIdGenerator(IdGenerator idGenerator) {
                throw new UnsupportedOperationException();
            }

            @Override
            public <T> T selectOne(String sql, Object[] args, Class<T> resultType) {
                throw new UnsupportedOperationException();
            }

            @Override
            public <T> java.util.List<T> selectList(String sql, Object[] args, Class<T> resultType) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int update(String sql, Object[] args) {
                throw new UnsupportedOperationException();
            }

            @Override
            public <T> T updateAndReturnGeneratedKey(String sql, Object[] args, Class<T> resultType) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int[] executeBatch(String sql, java.util.List<Object[]> batchArgs) {
                throw new UnsupportedOperationException();
            }

            @Override
            public <T> T selectOne(String sql, Object[] args, SqlExecutionContext context, Class<T> resultType) {
                throw new UnsupportedOperationException();
            }

            @Override
            public <T> java.util.List<T> selectList(String sql, Object[] args, SqlExecutionContext context, Class<T> resultType) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int update(String sql, Object[] args, SqlExecutionContext context) {
                throw new UnsupportedOperationException();
            }

            @Override
            public int[] executeBatch(String sql, java.util.List<Object[]> batchArgs, SqlExecutionContext context) {
                throw new UnsupportedOperationException();
            }

            @Override
            public <T> java.util.List<T> executeQuery(String sql, Object[] args, RowMapper<T> rowMapper) {
                throw new UnsupportedOperationException();
            }
        };
    }
}

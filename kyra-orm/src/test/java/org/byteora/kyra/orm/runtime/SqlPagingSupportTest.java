package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.orm.dynamic.SqlNodes;
import org.byteora.kyra.orm.mapper.BaseMapperImpl;
import org.byteora.kyra.orm.query.Column;
import org.byteora.kyra.orm.query.DSLContext;
import org.byteora.kyra.orm.query.Page;
import org.byteora.kyra.orm.query.Paging;
import org.byteora.kyra.orm.query.QueryDefinition;
import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.Tables;
import org.byteora.kyra.orm.query.WhereWrapper;
import org.byteora.kyra.orm.runtime.dialect.impl.DefaultCountQueryRewriter;
import org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor;
import org.byteora.kyra.orm.xml.SqlCommandType;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void sqlServerOnlyRecognizesAnOuterOrderBy() {
        var executor = dbTypeExecutor(DbType.SQLSERVER);
        for (String order : List.of("order by id", "OrDeR\nBy id", "ORDER /* sort */ BY id")) {
            String sql = "select id from orders " + order;
            var request = pagingSupport.buildPageRequest(executor, sql, null, 10, 0);
            assertEquals(sql + " OFFSET ? ROWS FETCH NEXT ? ROWS ONLY", request.sql());
        }
        for (String sql : List.of(
                "select row_number() over (partition by region ORDER BY id) as rn from orders",
                "select ' ORDER BY ' as label, id from orders /* ORDER BY id */ where id > 1",
                "select id from (select top 1 id from orders ORDER BY id) t")) {
            var request = pagingSupport.buildPageRequest(executor, sql, null, 10, 0);
            assertEquals(sql + " ORDER BY 1 OFFSET ? ROWS FETCH NEXT ? ROWS ONLY", request.sql());
        }
        assertThrows(SqlExecutorException.class, () -> pagingSupport.buildPageRequest(
                executor, "select top (3) id from orders", null, 2, 0));
    }

    @Test
    void xmlPagingHandlesTerminatorsAndKeepsNestedLimitAndBindings() {
        var executor = dbTypeExecutor(DbType.H2);
        for (String suffix : List.of(";", " -- report", "; -- report", " /* limit ? */;")) {
            String sql = "select x from (select x from system_range(1,5) limit #{n}) t "
                    + "where 'limit 1' <> '' order by x" + suffix;
            var page = GeneratedMapperSupport.selectPage(executor, getClass(), "report",
                    GeneratedMapperSupport.NO_ANNOTATIONS, SqlNodes.text(sql), new String[]{"n"},
                    new Object[]{3}, Paging.of(2, 2), Long.class);
            assertEquals(3L, page.total());
            assertEquals(List.of(3L), page.records());
        }
    }

    @Test
    void rawPageRejectsAnySecondOuterPaginationBeforeCount() {
        var executor = new DefaultSqlExecutor(null);
        executor.setDbType(DbType.H2);
        for (String sql : List.of("select x from t limit 0", "select 1 limit 3", "select x from t offset 2 rows",
                "select x from t fetch first 3 rows only", "select x from t order by x LIMIT /* page */ ?")) {
            var failure = assertThrows(SqlExecutorException.class, () -> pagingSupport.page(
                    executor, null, sql, null, Paging.of(1, 2), Long.class));
            assertTrue(failure.getMessage().contains("page("), failure::getMessage);
        }
        executor.addInterceptor((ctx, request) -> request.withSql(request.sql() + " limit 2"));
        assertThrows(SqlExecutorException.class, () -> pagingSupport.page(
                executor, null, "select x from t", null, Paging.of(1, 2), Long.class));
    }

    @Test
    void countAndPageRecognizeLimitExpressions() {
        var executor = dbTypeExecutor(DbType.H2);
        for (String limit : List.of("limit cast(? as integer)", "limit +2", "limit abs(?)")) {
            for (String projection : List.of("x", "abs(x)", "distinct x")) {
                var sql = "select " + projection + " from system_range(1,5) where x > ? " + limit;
                Object[] args = limit.contains("?") ? new Object[]{1, 2} : new Object[]{1};
                assertEquals(4L, pagingSupport.count(executor, null, sql, args));
                var error = assertThrows(SqlExecutorException.class, () ->
                        pagingSupport.page(executor, null, sql, args, Paging.of(1, 1), Long.class));
                assertTrue(error.getMessage().contains("page("));
            }
        }
    }

    @Test
    void mysqlSharedLockFollowsPaginationAndIsExcludedFromCount() {
        for (var db : List.of(DbType.MYSQL, DbType.MARIADB)) {
            var executor = dbTypeExecutor(db);
            String body = "select distinct id from t where status = ?";
            String lock = "LoCk /* shared */ IN SHARE MODE";
            var page = pagingSupport.buildPageRequest(executor, body + " " + lock + "; -- done",
                    new Object[]{"open"}, 5, 10);
            assertEquals(body + " LIMIT ? OFFSET ? " + lock, page.sql());
            assertArrayEquals(new Object[]{"open", 5, 10}, page.args());
            var count = pagingSupport.buildCountRequest(executor, body + " " + lock, new Object[]{"open"});
            assertEquals("select count(*) from (" + body + ") _count", count.sql());
            assertArrayEquals(new Object[]{"open"}, count.args());
            String nested = "select 'lock in share mode' from (select id from t lock in share mode) q";
            assertEquals(nested + " LIMIT ? OFFSET ?", pagingSupport.buildPageRequest(executor, nested, null, 1, 0).sql());
        }
    }

    @Test
    void signedOffsetDoesNotChangeCountOrAllowDoublePagination() {
        var executor = dbTypeExecutor(DbType.H2);
        String sql = "select x from system_range(1,5) where x > ? offset +2 rows";
        assertEquals(List.of(4L, 5L), executor.selectList(sql, new Object[]{1}, Long.class));
        assertEquals(4L, pagingSupport.count(executor, null, sql, new Object[]{1}));
        assertThrows(SqlExecutorException.class, () -> pagingSupport.buildPageRequest(executor, sql, new Object[]{1}, 1, 0));
        String predicate = "select id from t where offset + ? > 0";
        assertEquals("select count(*) from t where offset + ? > 0",
                pagingSupport.buildCountRequest(dbTypeExecutor(DbType.SQLITE), predicate, new Object[]{1}).sql());
    }

    @Test
    void lockingIsRemovedFromCountButFollowsPageWithItsOwnArguments() {
        var executor = dbTypeExecutor(DbType.H2);
        for (String order : List.of("", " order by x")) {
            String sql = "select x from system_range(1,5) where x > ?" + order + " for update";
            var page = pagingSupport.page(executor, null, sql, new Object[]{1}, Paging.of(1, 2), Long.class);
            assertEquals(4L, page.total());
            assertEquals(List.of(2L, 3L), page.records());
        }
        String sql = "select abs(id) from t where id > ? FOR /* lock */ UPDATE WAIT ?; -- note";
        var page = pagingSupport.buildPageRequest(executor, sql, new Object[]{1, 5}, 10, 20);
        assertEquals("select abs(id) from t where id > ? LIMIT ? OFFSET ? FOR /* lock */ UPDATE WAIT ?", page.sql());
        assertArrayEquals(new Object[]{1, 10, 20, 5}, page.args());
        var count = pagingSupport.buildCountRequest(executor, sql, new Object[]{1, 5});
        assertEquals("select count(*) from (select abs(id) from t where id > ?) _count", count.sql());
        assertArrayEquals(new Object[]{1}, count.args());
        String nested = "select 'for update' from (select id from t for update) a";
        assertEquals(nested + " LIMIT ? OFFSET ?", pagingSupport.buildPageRequest(executor, nested, null, 1, 0).sql());
    }

    @Test
    void countIgnoresOnlyOuterPagingRegardlessOfProjection() {
        var executor = dbTypeExecutor(DbType.H2);
        for (String projection : List.of("x", "abs(x)", "distinct x", "x + 0")) {
            String sql = "select " + projection + " from system_range(1,5) where x > ? limit ? offset ?";
            assertEquals(5L, pagingSupport.count(executor, null, sql, new Object[]{0, 2, 1}));
        }
        String grouped = "select x, count(*) from (select x from system_range(1,5) limit ?) t "
                + "where x > ? group by x order by x limit ? offset ?";
        assertEquals(2L, pagingSupport.count(executor, null, grouped, new Object[]{3, 1, 1, 1}));
    }

    @Test
    void h2CountAndPageAllowDuplicateColumnNamesWithoutLosingDistinctOrGrouping() {
        var executor = dbTypeExecutor(DbType.H2);
        String from = " from system_range(1,3) a cross join system_range(1,2) b";
        for (String source : List.of(from, from + " cross join system_range(1,2) copies")) {
            for (String sql : List.of("select distinct a.x,b.x" + source,
                    "select a.x,b.x" + source + " group by a.x,b.x")) {
                assertEquals(6L, pagingSupport.count(executor, null, sql, null));
                var page = pagingSupport.page(executor, null, sql + " order by a.x desc, b.x",
                        null, Paging.of(2, 2), Long.class);
                assertEquals(6L, page.total());
                assertEquals(List.of(2L, 2L), page.records());
            }
        }
    }

    @Test
    void h2CanCountWildcardJoinsWithDuplicateColumnNames() {
        var executor = dbTypeExecutor(DbType.H2);
        String from = " from system_range(1,3) a cross join system_range(1,2) b where a.x >= ?";
        for (String sql : List.of("select distinct *" + from, "select distinct a.*, b.*" + from,
                "select a.*, b.*" + from + " group by a.x,b.x")) {
            assertEquals(4L, pagingSupport.count(executor, null, sql + " limit ?", new Object[]{2, 1}));
            var page = pagingSupport.page(executor, null, sql + " order by a.x,b.x",
                    new Object[]{2}, Paging.of(2, 2), Long.class);
            assertEquals(4L, page.total());
            assertEquals(List.of(3L, 3L), page.records());
        }
    }

    @Test
    void h2DerivedNamesRespectExpressionsAndPreserveRetainedBindings() {
        var executor = dbTypeExecutor(DbType.H2);
        String sql = """
                select coalesce(a.x, cast(? as bigint)) as "id,?", b.x * 1 as "id,?",
                       concat('a,''?,', cast(? as varchar)) as tag, /* , ? */ count(*) as n,
                       (select max(x) from system_range(1,2)) as k, -- , ?
                       array[cast(? as int), 2] as arr
                from system_range(1,3) a cross join system_range(1,2) b
                where a.x >= ? group by a.x,b.x having count(*) >= ?
                order by case when a.x = ? then 0 else 1 end, n, b.x""";
        Object[] args = {0, "text", 7, 2, 1, 3};
        var count = pagingSupport.buildCountRequest(executor, sql + " limit ? offset ?",
                new Object[]{0, "text", 7, 2, 1, 3, 1, 2});
        assertArrayEquals(args, count.args());
        assertTrue(count.sql().contains(sql));
        assertEquals(4L, pagingSupport.executeCountRequest(executor, count));
        var page = pagingSupport.page(executor, null, sql, args, Paging.of(1, 2), Long.class);
        assertEquals(4L, page.total());
        assertEquals(List.of(3L, 3L), page.records());
    }

    @Test
    void h2DerivedNamesUseOnlyTheFirstProjectionAndNeverGuessWildcardWidth() {
        var executor = dbTypeExecutor(DbType.H2);
        for (String sql : List.of(
                "select 1 as x, 2 as x union all select 2,3 order by 1,2",
                "select distinct t.*, 0 as extra from (values (1,2),(2,3)) t(a,b)",
                "select distinct *, 0 as extra from (values (1,2),(2,3)) t(a,b)",
                "select distinct x,case x when 1,2 then 10 else 30 end,x from system_range(1,2)",
                "select distinct x,x is distinct from 1 as flag,x from system_range(1,2)")) {
            assertEquals(2L, pagingSupport.count(executor, null, sql, null), sql);
        }
    }

    @Test
    void pageBindsLargeOffsetsWithoutNarrowingAndSkipsOutOfRangeData() {
        var executor = dbTypeExecutor(DbType.H2);
        long offset = (Integer.MAX_VALUE - 1L) * 10;
        String sql = "select x from system_range(1,5)";
        var request = pagingSupport.buildPageRequest(executor, sql, null, 10, offset);
        assertArrayEquals(new Object[]{10, offset}, request.args());
        assertArrayEquals(new Object[]{offset, 10}, pagingSupport.buildPageRequest(
                dbTypeExecutor(DbType.SQLSERVER), sql, null, 10, offset).args());
        var page = pagingSupport.page(executor, null, sql, null, Paging.of(Integer.MAX_VALUE, 10), Long.class);
        assertEquals(5L, page.total());
        assertTrue(page.records().isEmpty());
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
    void wrappedCountShouldDropOuterLimitOffsetAndTheirBindings() {
        String sql = "select distinct name from user order by name limit ? offset ?";

        var count = pagingSupport.buildCountRequest(dbTypeExecutor(DbType.MYSQL), sql, new Object[]{10, 20});
        assertEquals("select count(*) from (select distinct name from user) _count", count.sql());
        assertArrayEquals(new Object[0], count.args());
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
    void rawCountWithoutContextShouldNotBindAnOrderArgumentToWhere() {
        SqlRequest count = new DefaultCountQueryRewriter().rewriteRaw(
                "select '?' as tag from orders where status = ? order by case when id = ? then 0 else 1 end",
                new Object[]{"PAID", 42}, null);
        assertEquals("select count(*) from orders where status = ?", count.sql());
        assertArrayEquals(new Object[]{"PAID"}, count.args());
    }

    @Test
    void countShouldSliceOnlyRealBindingsAndPreserveWhereText() {
        String from = """
                from users u
                where u.name = 'a   b '' ? order by (' and u.id = ? -- ) ? group by
                  and exists (select 1 from child where id = ? order by id limit 1)""";
        String sql = """
                select ' from ? ', `? from`, "from ?", ? as label /* ? from ( */
                """ + from + "\nORDER /* ? */ BY case when id = ? then 0 else 1 end limit ? offset ?";
        SqlRequest count = pagingSupport.buildCountRequest(dbTypeExecutor(DbType.MYSQL), sql,
                new Object[]{"label", 12, 34, 56, 10, 0});
        assertEquals("select count(*) " + from, count.sql());
        assertArrayEquals(new Object[]{12, 34}, count.args());
    }

    @Test
    void countShouldRespectDialectLiteralsAndIdentifiers() {
        for (var entry : java.util.Map.of(
                DbType.POSTGRESQL, "$tag$it's ? from ($tag$",
                DbType.H2, "$$ ? from ($$",
                DbType.ORACLE, "q'[it's ? from (]'",
                DbType.SQLSERVER, "[col]] ? from (]",
                DbType.SQLITE, "\"col\"\" ? from (\"",
                DbType.MARIADB, "'it\\'s ? from ('",
                DbType.MYSQL, "`col`` ? from (`"
        ).entrySet()) {
            String sql = "select " + entry.getValue() + ", ? from t where id = ? order by id";
            SqlRequest count = pagingSupport.buildCountRequest(dbTypeExecutor(entry.getKey()), sql, new Object[]{1, 2});
            assertEquals("select count(*) from t where id = ?", count.sql(), entry.getKey().name());
            assertArrayEquals(new Object[]{2}, count.args());
        }
    }

    @Test
    void countShouldKeepCteOutsideWrapperAndRemoveOnlyOuterOrderBy() {
        String prefix = "with src as (select id from t where id > ? order by id) ";
        String body = "select distinct id from src where id < ?";
        SqlRequest count = pagingSupport.buildCountRequest(dbTypeExecutor(DbType.SQLSERVER),
                prefix + body + " order by case when id = ? then 0 else 1 end", new Object[]{1, 7, 4});
        assertEquals(prefix + "select count(*) from (" + body + ") _count", count.sql());
        assertArrayEquals(new Object[]{1, 7}, count.args());
    }

    @Test
    void countShouldDropSqlServerOffsetFetchAndItsOrder() {
        String sql = "select distinct id from t order by id offset ? rows fetch next ? rows only";
        SqlRequest count = pagingSupport.buildCountRequest(dbTypeExecutor(DbType.SQLSERVER), sql, new Object[]{2, 5});
        assertEquals("select count(*) from (select distinct id from t) _count", count.sql());
        assertArrayEquals(new Object[0], count.args());
    }

    @Test
    void countShouldNotTreatQualifiedColumnNamesAsPagingClauses() {
        SqlRequest count = pagingSupport.buildCountRequest(dbTypeExecutor(DbType.SQLITE),
                "select t.id from t where t.offset = ? order by t.id limit /* ? */ ?", new Object[]{4, 2});
        assertEquals("select count(*) from t where t.offset = ?", count.sql());
        assertArrayEquals(new Object[]{4}, count.args());
    }

    @Test
    void countShouldIgnoreQuotedSortMarkersAndRetainOnlyFilterParameters() {
        String sql = "select distinct id from t where name = ? order by '?' /* ? */ limit ? offset ?";
        SqlRequest count = pagingSupport.buildCountRequest(dbTypeExecutor(DbType.MYSQL), sql, new Object[]{"a", 2, 3});
        assertEquals("select count(*) from (select distinct id from t where name = ?) _count", count.sql());
        assertArrayEquals(new Object[]{"a"}, count.args());
    }

    @Test
    void countShouldNotGuessWhenQuestionMarkIsAnOperatorOrSyntaxIsIncomplete() {
        for (String sql : java.util.List.of("select id from t where data ? 'id' and id = ? order by id",
                "select id from t where id = ? /* unfinished", "select id from t where (id = ?")) {
            SqlRequest count = pagingSupport.buildCountRequest(dbTypeExecutor(DbType.POSTGRESQL), sql, new Object[]{9});
            assertEquals("select count(*) from (" + sql + ") _count", count.sql());
            assertArrayEquals(new Object[]{9}, count.args());
        }
    }

    @Test
    void countShouldCountRowsOfUngroupedAggregatesAndSetOperations() {
        DefaultSqlExecutor executor = dbTypeExecutor(DbType.H2);
        for (String projection : java.util.List.of("count(*)", "sum(x)", "coalesce(max(x), 0)", "avg(x)")) {
            String sql = "select " + projection + " as result from system_range(1, 4) where x > ?";
            assertEquals(1L, pagingSupport.count(executor, null, sql, new Object[]{0}));
            assertEquals(1L, pagingSupport.count(executor, null, sql, new Object[]{9}));
        }
        String sql = "select x from system_range(1, 4) except select x from system_range(1, 3) order by x";
        assertEquals(1L, pagingSupport.count(executor, null, sql, null));
    }

    @Test
    void pageShouldRejectExplicitLimitsBeforeInterceptionEvenForEmptyQueries() {
        // Validation must precede even the first connection for dialect inference.
        DefaultSqlExecutor executor = new DefaultSqlExecutor(null);
        AtomicInteger intercepted = new AtomicInteger();
        executor.addInterceptor((context, request) -> {
            intercepted.incrementAndGet();
            return request;
        });
        IdTable ids = new IdTable();
        DSLContext dsl = new DSLContext(executor);
        var error = assertThrows(SqlExecutorException.class, () -> dsl.from(ids).limit(0).page(1, 5));
        assertTrue(error.getMessage().contains("limit("));
        assertTrue(error.getMessage().contains("page("));
        assertThrows(SqlExecutorException.class,
                () -> dsl.select(Long.class, ids.idColumn()).from(ids).limit(2, 3).page(Paging.of(1, 5)));
        var mapper = new BaseMapperImpl<>(executor, ids);
        assertThrows(SqlExecutorException.class,
                () -> mapper.page(Paging.of(1, 5), new WhereWrapper().limit(1)));
        assertEquals(0, intercepted.get());
    }

    @Test
    void countShouldIgnoreDslPagingWithoutChangingTheQueryOrItsBindings() throws Exception {
        DefaultSqlExecutor executor = dbTypeExecutor(DbType.H2);
        try (var connection = executor.getDataSource().getConnection();
             var statement = connection.createStatement()) {
            statement.execute("create table paging_ids as select x as id from system_range(1, 4)");
            IdTable ids = new IdTable();
            var id = ids.idColumn();
            var dsl = new DSLContext(executor);
            var grouped = dsl.select(Long.class, id).from(ids).where(id.gt(1L))
                    .groupBy(id).orderBy(id.asc()).limit(1, 1);
            AtomicInteger intercepted = new AtomicInteger();
            executor.addInterceptor((context, request) -> {
                intercepted.incrementAndGet();
                assertArrayEquals(new Object[]{1L}, request.args());
                return request.withSql(request.sql().replace("id > ?", "id > ? AND id < 4"));
            });
            assertEquals(2L, grouped.count());
            assertEquals(2L, dsl.from(ids).where(id.gt(1L)).limit(0).count());
            assertEquals(2L, new BaseMapperImpl<>(executor, ids).count(new WhereWrapper().where(id.gt(1L)).limit(5, 1)));
            assertEquals(3, intercepted.get());
            executor.getInterceptors().clear();
            var modelCount = executor.getSqlGenerator().rewriteCount(grouped.toDefinition(), DbType.H2);
            assertArrayEquals(new Object[]{1L}, modelCount.args());
            assertEquals(3L, pagingSupport.executeCountRequest(executor, modelCount));
            assertEquals(java.util.List.of(3L), grouped.list());
        }
    }

    @Test
    void defaultPagingShouldRenderOnceAndCustomPagingCanReadCachedModelCount() throws Exception {
        DefaultSqlExecutor executor = dbTypeExecutor(DbType.H2);
        try (var connection = executor.getDataSource().getConnection();
             var statement = connection.createStatement()) {
            statement.execute("create table paging_ids as select x as id from system_range(1, 3)");
            AtomicInteger renders = new AtomicInteger();
            AtomicInteger rewrites = new AtomicInteger();
            executor.setSqlGenerator(new DefaultSqlGenerator() {
                @Override
                public SqlRequest renderQuery(QueryDefinition definition, DbType dbType) {
                    renders.incrementAndGet();
                    return super.renderQuery(definition, dbType);
                }

                @Override
                public SqlRequest rewriteCount(QueryDefinition definition, DbType dbType) {
                    rewrites.incrementAndGet();
                    return super.rewriteCount(definition, dbType);
                }
            });
            Table<Long> ids = new IdTable();
            Tables.register(Long.class, ids);
            BaseMapperImpl<Long> mapper = new BaseMapperImpl<>(executor, Long.class);
            var query = new DSLContext(executor).from(ids);
            executor.addInterceptor((context, request) -> new SqlRequest(request.sql() + " where id < ?", new Object[]{3}));
            assertEquals(2L, query.count());
            assertEquals(2L, query.page(1, 1).total());
            assertEquals(2L, mapper.count(new WhereWrapper()));
            assertEquals(2L, mapper.page(Paging.of(1, 1), null).total());
            assertEquals(4, renders.get());
            assertEquals(0, rewrites.get());

            executor.setSqlPagingSupport(new DefaultSqlPagingSupport() {
                @Override
                public long count(SqlExecutor executor, SqlExecutionContext context, String sql, Object[] args) {
                    SqlRequest count = context.getCountRequest();
                    assertSame(count, context.withSqlExecutor(executor).withoutInterceptors().getCountRequest());
                    return executeCountRequest(executor, count);
                }
            });
            assertEquals(3L, query.count());
            assertEquals(3L, mapper.count(new WhereWrapper()));
            assertEquals(2, rewrites.get());
            executor.getInterceptors().clear();
            assertTrue(mapper.exists(new WhereWrapper()));
        } finally {
            Tables.clear();
        }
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

        Page<Long> noContext = pagingSupport.page(executor, null, "select id from users",
                null, Paging.of(1, 10), Long.class);
        assertEquals(page.records(), noContext.records());
        assertEquals(page.total(), noContext.total());
        assertEquals(2, interceptions.get());
    }

    private static DefaultSqlExecutor dbTypeExecutor(DbType dbType) {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:count-rewrite");
        DefaultSqlExecutor executor = new DefaultSqlExecutor(source);
        executor.setDbType(dbType);
        return executor;
    }

    private static final class IdTable extends Table<Long> {
        IdTable() {
            super(Long.class, "paging_ids");
        }

        @Override
        public Column<Long, Long> idColumn() {
            return column("id", Long.class);
        }

        @Override
        public String fieldName(String column) {
            return column;
        }

        @Override
        public String columnName(String field) {
            return field;
        }
    }
}

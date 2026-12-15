package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.orm.query.Column;
import org.byteora.kyra.orm.query.DSLContext;
import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.UpdateWrapper;
import org.byteora.kyra.orm.query.WhereWrapper;
import org.byteora.kyra.orm.runtime.dialect.CountQueryRewriter;
import org.byteora.kyra.orm.runtime.dialect.DeleteModel;
import org.byteora.kyra.orm.runtime.dialect.DialectCapabilities;
import org.byteora.kyra.orm.runtime.dialect.QueryModel;
import org.byteora.kyra.orm.runtime.dialect.RenderContext;
import org.byteora.kyra.orm.runtime.dialect.SqlDialect;
import org.byteora.kyra.orm.runtime.dialect.SqlDialectRegistry;
import org.byteora.kyra.orm.runtime.dialect.SqlDialects;
import org.byteora.kyra.orm.runtime.dialect.UpdateModel;
import org.byteora.kyra.orm.runtime.dialect.impl.AbstractSqlDialect;
import org.byteora.kyra.orm.runtime.dialect.impl.DefaultCountQueryRewriter;
import org.byteora.kyra.orm.runtime.dialect.impl.LimitOffsetPagingRenderer;
import org.byteora.kyra.orm.runtime.dialect.impl.OffsetFetchPagingRenderer;
import org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InjectedSqlDialectTest {
    private static final DbType DB = DbType.H2;
    private final IdTable ids = new IdTable("a");
    private final AtomicInteger rawCounts = new AtomicInteger();
    private final SqlDialect dialect = new AbstractSqlDialect("quoted", DB, name -> "\"" + name + "\"",
            SqlDialects.dialect(DB).capabilities(), new OffsetFetchPagingRenderer()) {
        @Override
        public CountQueryRewriter countQueryRewriter() {
            return new CountQueryRewriter() {
                private final DefaultCountQueryRewriter delegate = new DefaultCountQueryRewriter();

                @Override
                public SqlRequest rewrite(QueryModel queryModel, RenderContext context) {
                    return delegate.rewrite(queryModel, context);
                }

                @Override
                public SqlRequest rewriteRaw(String sql, Object[] args, RenderContext context) {
                    assertSame(dialect, context.dialect());
                    rawCounts.incrementAndGet();
                    var count = delegate.rewriteRaw(sql, args, context);
                    args[0] = null; // A rewriter's scratch array must not be reused for page data.
                    return count;
                }
            };
        }
    };
    private final DefaultSqlGenerator generator = new DefaultSqlGenerator(new SqlDialectRegistry() {
        @Override
        public SqlDialect require(DbType dbType) {
            assertEquals(DB, dbType);
            return dialect;
        }

        @Override
        public List<SqlDialect> all() {
            return List.of(dialect);
        }
    });

    @Test
    void allIdentifiersShouldUseTheActiveRenderContext() {
        IdTable joined = new IdTable("b");
        var key = ids.idColumn().as("k");
        var query = new DSLContext(executor()).select(Long.class, key).from(ids)
                .leftJoin(joined, ids.idColumn().eq(joined.idColumn()))
                .where(joined.idColumn().gt(2L)).groupBy(key).having(key.gt(3L)).orderBy(key.desc())
                .toDefinition();
        String sql = "SELECT \"a\".\"id\" AS \"k\" FROM \"ids\" \"a\" LEFT JOIN \"ids\" \"b\""
                + " ON \"a\".\"id\" = \"b\".\"id\" WHERE \"b\".\"id\" > ? GROUP BY \"k\" HAVING \"k\" > ?";
        assertEquals(sql + " ORDER BY \"k\" DESC", generator.renderQuery(query, DB).sql());
        assertEquals("select count(*) from (" + sql + ") \"_count\"", generator.rewriteCount(query, DB).sql());

        var context = new RenderContext(dialect);
        key.appendTo(context);
        assertEquals("\"id\" AS \"k\"", context.sql().toString());
        // Legacy DbType-only entry points must not see another generator's registry.
        assertEquals("ids a", ids.tableReference(DB));
        assertEquals("a", ids.qualifier(DB));
        assertEquals("SELECT a.* FROM ids a", new DefaultSqlGenerator().renderSelect(ids, null, DB).sql());
    }

    @Test
    void crudShouldUseOnePolicyForTablesAssignmentsAndPredicates() {
        var where = new WhereWrapper().where(ids.idColumn().eq(1L)).toDefinition();
        assertEquals("SELECT \"a\".* FROM \"ids\" \"a\" WHERE \"a\".\"id\" = ?",
                generator.renderSelect(ids, where, DB).sql());
        assertEquals("delete from \"ids\" \"a\" WHERE \"a\".\"id\" = ?",
                generator.renderDelete(ids, where, DB).sql());
        var update = new UpdateWrapper().set(ids.idColumn(), 2L).where(ids.idColumn().eq(1L));
        assertEquals("update \"ids\" \"a\" set \"id\" = ? WHERE \"a\".\"id\" = ?",
                generator.renderUpdate(ids, update.toDefinition(), DB).sql());
        assertEquals("insert into \"ids\" (\"id\") values (?)",
                generator.renderInsert(new IdTable(null), List.of("id"), List.of(1L), DB).sql());
    }

    @Test
    void mutationLimitsRespectTheSpecificOperationBeforeRendering() {
        var update = new UpdateModel(ids, new UpdateWrapper().set(ids.idColumn(), 5L)
                .where(ids.idColumn().eq(2L)).limit(1).toDefinition());
        var delete = new DeleteModel(ids, new WhereWrapper().where(ids.idColumn().eq(2L))
                .orderBy(ids.idColumn().desc()).limit(1).toDefinition());
        for (boolean updateOnly : List.of(true, false)) {
            var capabilities = new DialectCapabilities(false, updateOnly, !updateOnly, false, false, true, true, false);
            var custom = new AbstractSqlDialect("asymmetric", DB, dialect.identifiers(),
                    capabilities, new LimitOffsetPagingRenderer()) {};
            var context = new RenderContext(custom);
            if (updateOnly) {
                assertThrows(SqlExecutorException.class, () -> custom.deleteRenderer().render(delete, context));
                var allowed = custom.updateRenderer().render(update, context);
                assertEquals("update \"ids\" \"a\" set \"id\" = ? WHERE \"a\".\"id\" = ? LIMIT ?", allowed.sql());
                assertArrayEquals(new Object[]{5L, 2L, 1}, allowed.args());
            } else {
                assertThrows(SqlExecutorException.class, () -> custom.updateRenderer().render(update, context));
                var allowed = custom.deleteRenderer().render(delete, context);
                assertEquals("delete from \"ids\" \"a\" WHERE \"a\".\"id\" = ? ORDER BY \"a\".\"id\" DESC LIMIT ?", allowed.sql());
                assertArrayEquals(new Object[]{2L, 1}, allowed.args());
            }
        }
    }

    @Test
    void countAndPageShouldUseInjectedDialectAfterOneInterception() throws Exception {
        var executor = executor();
        var paging = new DefaultSqlPagingSupport();
        var request = paging.buildPageRequest(executor, "select ?", new Object[]{null}, 5, 10);
        assertEquals("select ? OFFSET ? ROWS FETCH NEXT ? ROWS ONLY", request.sql());
        assertArrayEquals(new Object[]{null, 10, 5}, request.args());
        var appended = generator.appendPaging("select ?", new Object[]{null}, DB, false, 5, 10);
        assertEquals(request.sql(), appended.sql());
        assertArrayEquals(request.args(), appended.args());

        try (var connection = executor.getDataSource().getConnection();
             var statement = connection.createStatement()) {
            statement.execute("create table \"ids\" as select x as \"id\" from system_range(1, 4)");
            AtomicInteger intercepted = new AtomicInteger();
            executor.addInterceptor((context, original) -> {
                intercepted.incrementAndGet();
                return original.withArgs(new Object[]{2L});
            });
            var query = new DSLContext(executor).from(ids).where(ids.idColumn().gt(0L)).orderBy(ids.idColumn().asc());
            assertEquals(2L, query.count());
            var page = query.page(2, 1);
            assertEquals(2L, page.total());
            assertEquals(List.of(4L), page.records());
            assertEquals(2, intercepted.get());
            assertEquals(2, rawCounts.get());
        }
    }

    private DefaultSqlExecutor executor() {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:injected-dialect");
        var executor = new DefaultSqlExecutor(source);
        executor.setDbType(DB);
        executor.setSqlGenerator(generator);
        return executor;
    }

    private static final class IdTable extends Table<Long> {
        IdTable(String alias) {
            super(Long.class, "ids", alias);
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

package org.byteora.kyra.orm.query;

import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.DefaultSqlGenerator;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.dialect.RenderContext;
import org.byteora.kyra.orm.runtime.dialect.SqlDialects;
import org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LargeQueryTest {
    @Test
    void snapshotDoesNotRetainMutableInputs() {
        var table = new IdTable("ids", null);
        var ids = new ArrayList<>(List.of(1L, 2L));
        var builder = new PredicateBuilder().condition(table.idColumn().in(ids)).or(table.idColumn().eq(4L));
        var orders = new ArrayList<>(List.of(table.idColumn().asc()));
        var columns = new ArrayList<SqlExpression>(List.of(table.idColumn()));
        var definition = new QueryDefinition(columns, false, table, List.of(), List.of(), null,
                new WhereDefinition(builder.build(), orders, null, null));
        ids.clear();
        orders.clear();
        columns.clear();
        builder.or(table.idColumn().eq(7L));
        var request = new DefaultSqlGenerator().renderQuery(definition, DbType.H2);
        assertEquals(List.of(1L, 2L, 4L), List.of(request.args()));
        assertEquals(1, definition.where().orders().size());
        assertEquals(1, definition.selectExpressions().size());
        assertThrows(UnsupportedOperationException.class, definition.selectExpressions()::clear);
    }

    @Test
    void longInListsStayOnePredicateAndBothEmbeddedDatabasesExecuteThem() throws Exception {
        var values = IntStream.rangeClosed(1, 1001).boxed().toList();
        var users = new IdTable("ids", null);
        var context = new RenderContext(SqlDialects.dialect(DbType.H2));
        users.idColumn().in(values).appendTo(context);
        String sql = context.sql().toString();
        assertTrue(sql.startsWith("(id IN ("), sql);
        assertTrue(sql.contains(") OR id IN ("), sql);
        assertEquals(1001, context.args().size());

        for (String url : List.of("jdbc:h2:mem:large-query", "jdbc:sqlite::memory:")) {
            try (var connection = DriverManager.getConnection(url); var statement = connection.createStatement()) {
                statement.execute("create table ids(id int primary key)");
                statement.execute("insert into ids values (1), (1001)");
                try (var query = connection.prepareStatement("select count(*) from ids where " + sql)) {
                    for (int i = 0; i < context.args().size(); i++) query.setObject(i + 1, context.args().get(i));
                    try (var result = query.executeQuery()) {
                        result.next();
                        assertEquals(2, result.getInt(1), url);
                    }
                }
            }
        }
    }

    @Test
    void sliceAndSeekDoNotCountAndKeepThePageWindow() throws Exception {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:seek;DB_CLOSE_DELAY=-1");
        var executor = new DefaultSqlExecutor(source);
        executor.setDbType(DbType.H2);
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("create table ids(id bigint primary key, name varchar)");
            statement.execute("insert into ids values (1, 'a'), (2, 'b'), (3, 'c'), (4, 'd')");
        }
        var dsl = new DSLContext(executor);
        var table = new IdTable("ids", null);
        var counted = new int[1];
        var operations = new ArrayList<String>();
        executor.addInterceptor((context, request) -> {
            operations.add(context.getStatementId());
            if (request.sql().contains("count(")) counted[0]++;
            return request;
        });
        Page<Long> slice = dsl.from(table).orderBy(table.idColumn().asc()).slice(2, 2);
        assertNull(slice.total());
        assertEquals(List.of(3L, 4L), slice.records());
        assertEquals(List.of(3L, 4L), dsl.from(table).where(table.idColumn().ge(2L)).seek(2L, 2));
        assertEquals(0, counted[0]);
        assertEquals(List.of("slice", "seek"), operations);
        assertThrows(SqlExecutorException.class, () ->
                dsl.query(Long.class).from(table).groupBy(table.idColumn()).seek(null, 2));
        assertThrows(SqlExecutorException.class, () ->
                dsl.query(Long.class).from(table).leftJoin(table, table.idColumn().eq(1L)).seek(null, 2));
        var query = dsl.from(table).where(p -> p.eq(table.idColumn(), 1L).or(table.idColumn().ge(3L)))
                .orderBy(table.idColumn().desc()).limit(1);
        assertEquals(List.of(3L, 4L), query.seek(2L, 2));
        assertEquals(List.of(1L, 3L), query.seek(null, 2));
        assertEquals(List.of(4L), query.list());
        assertEquals(3L, query.count());
    }

    private static final class IdTable extends Table<Long> {
        private IdTable(String name, String alias) {
            super(Long.class, name, alias);
        }

        @Override public Column<Long, Long> idColumn() { return column("id", Long.class); }
        @Override public String fieldName(String column) { return column; }
        @Override public String columnName(String field) { return field; }
    }
}

package org.byteora.kyra.orm.mapper;

import org.byteora.kyra.core.annotation.Reflect;
import org.byteora.kyra.orm.query.Column;
import org.byteora.kyra.orm.query.Conditions;
import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.UpdateWrapper;
import org.byteora.kyra.orm.query.WhereWrapper;
import org.byteora.kyra.orm.query.Wrapper;
import org.byteora.kyra.orm.runtime.SqlExecutionContext;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor;
import org.byteora.kyra.orm.xml.SqlCommandType;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WriteGuardTest {
    @Reflect
    public static class Item {
        public Long id;
        public String name;
    }

    @Test
    void unqualifiedWritesRequireAnExplicitAllMethodAndKeepCommandContext() throws SQLException {
        var source = new JdbcDataSource();
        source.setURL("jdbc:h2:mem:write-guard;DB_CLOSE_DELAY=-1");
        var seen = new AtomicReference<SqlExecutionContext>();
        var executor = new DefaultSqlExecutor(source) {
            int batches;

            @Override
            public int executeOrderedBatch(java.util.List<org.byteora.kyra.orm.runtime.SqlRequest> requests,
                                           SqlExecutionContext context) {
                batches++;
                seen.set(context);
                return super.executeOrderedBatch(requests, context);
            }
        };
        executor.setWriteBatchSize(2);
        executor.addInterceptor((context, request) -> {
            seen.set(context);
            return request;
        });
        var table = new ItemTable();
        var mapper = new org.byteora.kyra.orm.mapper.BaseMapperImpl<>(executor, table);
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("create table items(id bigint primary key, name varchar)");
        }
        assertThrows(SqlExecutorException.class, () -> mapper.delete(null));
        assertThrows(SqlExecutorException.class, () -> mapper.update(Wrapper.update().set(table.name, "x")));

        var rows = new ArrayList<Item>();
        for (long id = 1; id <= 5; id++) {
            var item = new Item();
            item.id = id;
            item.name = "n" + id;
            rows.add(item);
        }
        assertEquals(5, mapper.insert(rows));
        assertEquals(SqlCommandType.INSERT, seen.get().getCommandType());
        assertEquals("insert", seen.get().getStatementId());
        assertEquals(3, executor.batches);

        var all = table.id.notIn(List.of());
        var none = table.id.in(List.of());
        var one = table.id.eq(1L);
        assertThrows(SqlExecutorException.class, () -> mapper.delete(Wrapper.where().where(all)));
        assertThrows(SqlExecutorException.class, () -> mapper.delete(Wrapper.where().where(Conditions.not(none))));
        assertThrows(SqlExecutorException.class, () -> mapper.update(Wrapper.update().set(table.name, "x")
                .where(Conditions.or(one, Conditions.group(all)))));
        assertThrows(SqlExecutorException.class, () -> mapper.delete(Wrapper.where()
                .where(p -> p.condition(one).or(n -> n.notIn(table.id, List.of())))));
        assertEquals(0, mapper.delete(Wrapper.where().where(none)));
        assertEquals(1, mapper.update(Wrapper.update().set(table.name, "x").where(one, all)));
        assertEquals(5, mapper.count(Wrapper.where().where(all)));
        assertEquals(1, mapper.deleteById(1L));
        assertEquals(SqlCommandType.DELETE, seen.get().getCommandType());
        assertEquals("deleteById", seen.get().getStatementId());
        assertEquals(4, mapper.deleteAll());
        executor.setAllowsUnqualifiedWrites(true);
        assertEquals(0, mapper.delete(new WhereWrapper()));
        assertEquals(0, mapper.update(new UpdateWrapper().set(table.name, "y")));
        assertNull(mapper.selectById(1L));
    }

    private static final class ItemTable extends Table<Item> {
        private final Column<Item, Long> id = column("id", Long.class);
        private final Column<Item, String> name = column("name", String.class);

        private ItemTable() {
            super(Item.class, "items", null);
        }

        @Override public Column<Item, ?> idColumn() { return id; }
        @Override public String fieldName(String column) { return column; }
        @Override public String columnName(String field) { return field; }
    }
}

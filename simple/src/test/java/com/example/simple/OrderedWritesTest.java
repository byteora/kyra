package com.example.simple;

import com.example.simple.entity.User;
import org.byteora.kyra.orm.mapper.BaseMapperImpl;
import org.byteora.kyra.orm.query.Column;
import org.byteora.kyra.orm.query.DSLContext;
import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.Tables;
import org.byteora.kyra.orm.query.UpdateDefinition;
import org.byteora.kyra.orm.query.Wrapper;
import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.DefaultSqlGenerator;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.SqlRequest;
import org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor;
import org.h2.jdbcx.JdbcConnectionPool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class OrderedWritesTest {
    private final JdbcConnectionPool pool = JdbcConnectionPool.create(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DATABASE_TO_LOWER=TRUE", "sa", "");
    private final DefaultSqlExecutor executor = new DefaultSqlExecutor(pool);
    private final DSLContext dsl = new DSLContext(executor);

    @BeforeEach
    void createTables() {
        for (String name : List.of("users", "users_archive")) {
            executor.update("create table " + name + "(id bigint primary key, name varchar, age int,"
                    + " seq bigint generated always as identity)", null);
        }
    }

    @AfterEach
    void close() {
        int active = pool.getActiveConnections();
        pool.dispose();
        assertEquals(0, active);
    }

    @Test
    void physicalTableAndAliasSurviveDslAndTemplateReuse() {
        var archive = new UserTable("users_archive", null);
        var alias = new UserTable("users_archive", "a");
        var archived = new BaseMapperImpl<>(executor, archive);
        dsl.insert(user(1, "active"));
        archived.insert(user(1, "old"));
        dsl.updateById(user(1, "live"));
        archived.updateById(user(1, "saved"));
        assertEquals("saved", name("users_archive", 1));
        assertEquals(1, dsl.update(alias, Wrapper.update()
                .set(alias.columnRef("name"), "changed").where(alias.idColumn().eq(1L))));
        assertEquals("changed", name("users_archive", 1));
        assertEquals(1, dsl.delete(archive, Wrapper.where().where(archive.idColumn().eq(1L))));
        assertNull(name("users_archive", 1));
        assertEquals("live", name("users", 1));
        assertEquals("users", Tables.get(User.class).tableName());
    }

    @Test
    void adjacentShapesOnlyAndNoOpUpdatesAreSkipped() {
        List<String> seen = new ArrayList<>();
        executor.addInterceptor((context, request) -> {
            seen.add(request.sql());
            return request;
        });
        assertEquals(3, dsl.insert(List.of(user(1, "a"), new User(2L, "b", 10, null), user(3, "c"))));
        assertEquals(3, dsl.updateById(List.of(user(1, "first"), user(1, null),
                new User(1L, "second", 20, null), user(1, "last"))));
        assertEquals(6, seen.size());
        assertEquals(seen.get(0), seen.get(2));
        assertNotEquals(seen.get(0), seen.get(1));
        assertEquals(seen.get(3), seen.get(5));
        assertNotEquals(seen.get(3), seen.get(4));
        assertEquals(List.of(1L, 2L, 3L), executor.executeQuery(
                "select id from users order by seq", null, rs -> rs.getLong(1)));
        assertEquals("last", name("users", 1));
        assertEquals(20, executor.selectOne("select age from users where id=1", null, Integer.class));
    }

    @Test
    void customGeneratorsOwnBothSqlAndBindingsEvenOnWarmPaths() {
        DefaultSqlExecutor other = new DefaultSqlExecutor(pool);
        executor.setSqlGenerator(new TaggedGenerator("users"));
        other.setSqlGenerator(new TaggedGenerator("users_archive"));
        var second = new DSLContext(other);
        dsl.insert(user(1, "alice"));
        second.insert(List.of(user(1, "bob"), user(2, "carol")));
        assertEquals("alice", name("users", 1));
        assertEquals("bob", name("users_archive", 1));
        dsl.updateById(user(1, "one"));
        second.updateById(List.of(user(1, "two"), user(2, "three")));
        assertEquals("one!", name("users", 1));
        assertEquals("two!", name("users_archive", 1));
        assertEquals("three!", name("users_archive", 2));
        executor.setSqlGenerator(new DefaultSqlGenerator());
        dsl.updateById(user(1, "plain"));
        assertEquals("plain", name("users", 1));
    }

    @Test
    void laterChunkFailureRollsBackEarlierChunks() {
        var users = new ArrayList<>(IntStream.rangeClosed(1, 1024).mapToObj(i -> user(i, "name" + i)).toList());
        users.add(user(1, "duplicate"));
        assertThrows(SqlExecutorException.class, () -> executor.inTransaction(() -> dsl.insert(users)));
        assertEquals(0L, dsl.from(Tables.get(User.class)).count());
        users.removeLast();
        assertEquals(1024, executor.inTransaction(() -> dsl.insert(users)));
        assertEquals("name1024", name("users", 1024));
    }

    private String name(String table, long id) {
        return executor.selectOne("select name from " + table + " where id=?", new Object[]{id}, String.class);
    }

    private static User user(long id, String name) {
        return new User(id, name, null, null);
    }

    private static final class UserTable extends Table<User> {
        UserTable(String tableName, String alias) { super(User.class, tableName, alias); }
        @Override public Column<User, Long> idColumn() { return column("id", Long.class); }
        @Override public String fieldName(String column) { return column; }
        @Override public String columnName(String field) { return field; }
    }

    private static final class TaggedGenerator extends DefaultSqlGenerator {
        private final String target;
        TaggedGenerator(String target) { this.target = target; }

        @Override
        public SqlRequest renderInsert(Table<?> table, List<String> columns, List<Object> args, DbType dbType) {
            return new SqlRequest("insert into " + target + " (name,id) values(?,?)",
                    new Object[]{args.get(1), args.get(0)});
        }

        @Override
        public SqlRequest renderUpdate(Table<?> table, UpdateDefinition definition, DbType dbType) {
            Object[] args = super.renderUpdate(table, definition, dbType).args();
            return new SqlRequest("update " + target + " set name=concat(?, ?) where id=?",
                    new Object[]{args[0], "!", args[1]});
        }
    }
}

package org.byteora.kyra.orm;

import org.byteora.kyra.orm.query.Column;
import org.byteora.kyra.orm.query.Conditions;
import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.Functions;
import org.byteora.kyra.orm.query.Wrapper;
import org.byteora.kyra.orm.runtime.DefaultSqlGenerator;
import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.SqlRequest;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UpdateWrapperTest {
    private final DefaultSqlGenerator sqlGenerator = new DefaultSqlGenerator();

    @Test
    void unsupportedMutationLimitsFailBeforeExecution() {
        var users = TestUserTable.USERS;
        var update = Wrapper.update().set(users.AGE, 42).limit(1).toDefinition();
        var delete = Wrapper.where().limit(1).toDefinition();
        for (var db : List.of(DbType.POSTGRESQL, DbType.ORACLE, DbType.SQLSERVER)) {
            assertThrows(SqlExecutorException.class, () -> sqlGenerator.renderUpdate(users, update, db));
            assertThrows(SqlExecutorException.class, () -> sqlGenerator.renderDelete(users, delete, db));
            assertThrows(SqlExecutorException.class, () ->
                    sqlGenerator.appendPaging("delete from users", null, db, true, 1, null));
        }
    }

    @Test
    void mutationLimitOnlyDialectsOmitZeroOffsetAndRejectNonzeroOffsets() {
        var users = TestUserTable.USERS;
        for (var db : List.of(DbType.MYSQL, DbType.MARIADB, DbType.H2)) {
            var update = Wrapper.update().set(users.AGE, 42).where(users.ID.eq(1L));
            var delete = Wrapper.where().where(users.ID.eq(1L));
            var changed = sqlGenerator.renderUpdate(users, update.limit(0, 2).toDefinition(), db);
            assertEquals("update users set age = ? WHERE id = ? LIMIT ?", changed.sql());
            assertArrayEquals(new Object[]{42, 1L, 2}, changed.args());
            var removed = sqlGenerator.renderDelete(users, delete.limit(0, 2).toDefinition(), db);
            assertEquals("delete from users WHERE id = ? LIMIT ?", removed.sql());
            assertArrayEquals(new Object[]{1L, 2}, removed.args());
            assertThrows(SqlExecutorException.class, () ->
                    sqlGenerator.renderUpdate(users, update.limit(1, 2).toDefinition(), db));
            assertThrows(SqlExecutorException.class, () ->
                    sqlGenerator.renderDelete(users, delete.limit(1, 2).toDefinition(), db));
            assertEquals("SELECT * FROM users LIMIT ? OFFSET ?", sqlGenerator.renderSelect(
                    users, Wrapper.where().limit(1, 2).toDefinition(), db).sql());
        }
    }

    @Test
    void h2ExecutesLimitedUpdatesAndDeletes() throws SQLException {
        var users = TestUserTable.USERS;
        var update = sqlGenerator.renderUpdate(users,
                Wrapper.update().set(users.AGE, 42).limit(0, 1).toDefinition(), DbType.H2);
        var delete = sqlGenerator.renderDelete(users,
                Wrapper.where().where(users.AGE.eq(42)).limit(0, 1).toDefinition(), DbType.H2);
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:");
             var statement = connection.createStatement()) {
            statement.execute("create table users(age int)");
            statement.execute("insert into users values (1), (2)");
            for (var request : List.of(update, delete)) {
                try (var write = connection.prepareStatement(request.sql())) {
                    write.setObject(1, request.args()[0]);
                    write.setObject(2, request.args()[1]);
                    assertEquals(1, write.executeUpdate());
                }
            }
        }
    }

    @Test
    void sqliteKeepsMutationOffsetsAndBindingOrder() {
        var users = TestUserTable.USERS;
        var delete = sqlGenerator.renderDelete(users,
                Wrapper.where().where(users.AGE.eq(42)).limit(3, 2).toDefinition(), DbType.SQLITE);
        assertEquals("delete from users WHERE age = ? LIMIT ? OFFSET ?", delete.sql());
        assertArrayEquals(new Object[]{42, 2, 3}, delete.args());
    }

    @Test
    void insertRequiresAValuePerColumnEvenWhenTheTemplateIsCached() {
        var users = TestUserTable.USERS;
        var columns = List.of("id", "age");
        assertThrows(IllegalArgumentException.class, () ->
                sqlGenerator.renderInsert(users, columns, List.of(1), DbType.MYSQL));
        var valid = sqlGenerator.renderInsert(users, columns, List.of(1, 42), DbType.MYSQL);
        assertArrayEquals(new Object[]{1, 42}, valid.args());
        assertThrows(IllegalArgumentException.class, () ->
                sqlGenerator.renderInsert(users, columns, List.of(1, 42, 0), DbType.MYSQL));
    }

    @Test
    void updateSetShouldSupportExpressions() {
        TestUserTable users = TestUserTable.USERS;

        SqlRequest request = sqlGenerator.renderUpdate(users, Wrapper.update()
                .set(users.NAME, Functions.ifElse(Conditions.ge(users.AGE, 18), "adult", "minor"))
                .where(where -> where.eq(users.ID, 1L))
                .toDefinition(), DbType.MYSQL);

        assertEquals(
                "update users set name = IF(age >= ?, ?, ?) WHERE id = ?",
                request.sql());
        assertArrayEquals(new Object[]{18, "adult", "minor", 1L}, request.args());
    }

    @Test
    void updateSetShouldSupportNullLiteralValues() {
        TestUserTable users = TestUserTable.USERS;

        SqlRequest request = sqlGenerator.renderUpdate(users, Wrapper.update()
                .setNull(users.NAME)
                .where(where -> where.eq(users.ID, 1L))
                .toDefinition(), DbType.MYSQL);

        assertEquals(
                "update users set name = ? WHERE id = ?",
                request.sql());
        assertArrayEquals(new Object[]{null, 1L}, request.args());
    }

    private static final class TestUser {
    }

    private static final class TestUserTable extends Table<TestUser> {
        private static final TestUserTable USERS = new TestUserTable("users", null);

        private final Column<TestUser, Long> ID = column("id", Long.class);
        private final Column<TestUser, String> NAME = column("name", String.class);
        private final Column<TestUser, Integer> AGE = column("age", Integer.class);

        private TestUserTable(String tableName, String alias) {
            super(TestUser.class, tableName, alias);
        }

        @Override
        public Column<TestUser, ?> idColumn() {
            return ID;
        }

        @Override
        public String fieldName(String column) {
            return switch (column) {
                case "id" -> "id";
                case "name" -> "name";
                case "age" -> "age";
                default -> column;
            };
        }

        @Override
        public String columnName(String field) {
            return switch (field) {
                case "id" -> "id";
                case "name" -> "name";
                case "age" -> "age";
                default -> field;
            };
        }
    }
}

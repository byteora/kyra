package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.core.IEnum;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TypeConverterIEnumTest {

    enum Status implements IEnum<Integer> {
        ON(1), OFF(0);

        private final int code;

        Status(int code) {
            this.code = code;
        }

        @Override
        public Integer getValue() {
            return code;
        }
    }

    private final TypeConverter typeConverter = new TypeConverter();

    enum Flag implements IEnum<Character> {
        YES;
        @Override public Character getValue() { return 'Y'; }
    }

    enum Count implements IEnum<Number> {
        ONE;
        @Override public Number getValue() { return 1; }
    }

    enum Codes implements IEnum<List<Integer>> {
        PAIR;
        @Override public List<Integer> getValue() { return List.of(1, 2); }
    }

    enum BinaryCode implements IEnum<byte[]> {
        PAIR;
        @Override public byte[] getValue() { return new byte[]{1, 2}; }
    }

    @Test
    void jdbcBinaryEnumMatchesReturnedBytesByValue() throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:");
             var statement = connection.prepareStatement("select cast(? as varbinary), X'0201'")) {
            statement.setObject(1, typeConverter.fieldToColumn(BinaryCode.PAIR));
            try (var row = statement.executeQuery()) {
                row.next();
                assertSame(BinaryCode.PAIR, typeConverter.cast(row, 1, BinaryCode.class));
                assertThrows(SqlExecutorException.class, () -> typeConverter.cast(row, 2, BinaryCode.class));
            }
        }
    }

    @Test
    void enumCodesUseTheSameJdbcConversionsAsScalarValues() throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:");
             var statement = connection.createStatement();
             var row = statement.executeQuery("select 'Y', null, 'Yes', 1")) {
            row.next();
            assertSame(Flag.YES, typeConverter.cast(row, 1, Flag.class));
            assertNull(typeConverter.cast(row, 2, Flag.class));
            assertThrows(SqlExecutorException.class, () -> typeConverter.cast(row, 3, Flag.class));
            assertSame(Count.ONE, typeConverter.cast(row, 4, Count.class));
        }
    }

    @Test
    void parameterizedEnumValueRequestsItsRawJdbcClass() throws SQLException {
        var row = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
                new Class<?>[]{ResultSet.class}, (proxy, method, args) -> {
                    assertEquals("getObject", method.getName());
                    assertEquals(List.class, args[1]);
                    return List.of(1, 2);
                });
        assertSame(Codes.PAIR, typeConverter.cast(row, 1, Codes.class));
    }

    @Test
    void fieldToColumnUsesGetValue() {
        assertEquals(1, typeConverter.fieldToColumn(Status.ON));
        assertEquals(0, typeConverter.fieldToColumn(Status.OFF));
    }

    @Test
    void castUsesParse() throws SQLException {
        ResultSet resultSet = resultSet(1);
        assertSame(Status.ON, typeConverter.cast(resultSet, 1, Status.class));
    }

    private ResultSet resultSet(Object value) {
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class[]{ResultSet.class},
                (proxy, method, args) -> {
                    if ("getObject".equals(method.getName())) {
                        return value;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}

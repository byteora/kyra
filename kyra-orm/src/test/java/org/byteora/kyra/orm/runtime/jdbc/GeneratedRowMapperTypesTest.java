package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.core.TypeRef;
import org.byteora.kyra.core.annotation.Reflect;
import org.byteora.kyra.core.runtime.FieldInfo;
import org.byteora.kyra.core.runtime.Reflector;
import org.byteora.kyra.core.runtime.ReflectorRegistry;
import org.byteora.kyra.orm.runtime.CustomTypeConverter;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

public class GeneratedRowMapperTypesTest {
    private final DefaultSqlExecutor executor;

    public GeneratedRowMapperTypesTest() {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:");
        executor = new DefaultSqlExecutor(dataSource);
    }

    @Reflect
    public static class GenericBase<T> {
        public T value;
    }

    @Reflect
    public static final class IntBox extends GenericBase<Integer> {}

    @Reflect
    public static class Mid<U> extends GenericBase<U> {}

    @Reflect
    public static final class Leaf extends Mid<Integer> {}

    @Reflect
    public static final class Shadow<T> extends GenericBase<Long> {
        public T other;
    }

    @Reflect
    public record Box<T>(T value) {}

    @Reflect
    public static class Bounded<T extends Long> {
        public T value;
    }

    @Reflect
    public static final class Amount {
        public Number amount;
    }

    @Reflect
    public record Operator(Long operatorId) {}

    @Reflect
    public record NamedRow(String name) {}

    @Test
    void duplicateNameColumnsKeepTheFirstValueEvenWhenNull() {
        assertEquals(new NamedRow("first"), executor.selectOne(
                "select 'first' as \"name\", 'second' as \"name\"", null, NamedRow.class));
        assertEquals(new NamedRow(null), executor.selectOne(
                "select null as \"name\", 'second' as \"name\"", null, NamedRow.class));
    }

    @Test
    void exactOperatorIdWinsEvenWhenNullAndSkipsConversionOfOtherColumns() {
        assertEquals(new Operator(99L), executor.selectOne(
                "select 'invalid' as operator_id, 99 as \"operatorId\"", null, Operator.class));
        assertEquals(new Operator(null), executor.selectOne(
                "select cast(null as bigint) as \"operatorId\", 42 as operator_id", null, Operator.class));
    }

    @Test
    void numberRetainsJdbcTypesPrecisionAndNulls() {
        var decimal = new BigDecimal("12345678901234567890.1234567890");
        String sql = "select cast(? as decimal(30,10)) as amount, 7 as qty, "
                + "cast(9007199254740993 as bigint) as total, cast(null as int) as missing";
        Object[] args = {decimal};
        assertEquals(decimal, executor.selectOne(sql, args, Number.class));
        assertEquals(decimal, executor.selectOne(sql, args, Amount.class).amount);
        assertNull(executor.selectOne("select null", null, Number.class));
        assertNull(executor.selectOne("select null as amount", null, Amount.class).amount);
        for (var type : List.of(new TypeRef<Map<String, Number>>() {}.type(),
                new TypeRef<Map<String, ? extends Number>>() {}.type())) {
            Map<String, ? extends Number> row = executor.selectOne(sql, args, type);
            assertEquals(decimal, row.get("AMOUNT"));
            assertEquals(7, row.get("QTY"));
            assertEquals(9007199254740993L, row.get("TOTAL"));
            assertTrue(row.containsKey("MISSING"));
            assertNull(row.get("MISSING"));
        }
    }

    @Test
    void numberRejectsStringsUnlessARegisteredConverterHandlesThem() {
        String sql = "select '42' as amount";
        var mapType = new TypeRef<Map<String, ? extends Number>>() {}.type();
        var failure = assertThrows(SqlExecutorException.class, () -> executor.selectOne(sql, null, Amount.class));
        assertTrue(failure.getMessage().contains("column 'AMOUNT' to field 'amount'"));
        assertTrue(failure.getMessage().contains("java.lang.String to type java.lang.Number"));
        assertThrows(SqlExecutorException.class, () -> executor.selectOne(sql, null, Number.class));
        assertThrows(SqlExecutorException.class, () -> executor.selectOne(sql, null, mapType));

        executor.getTypeConverter().register(new CustomTypeConverter() {
            @Override public boolean supports(Class<?> type) { return type == Number.class; }
            @Override public Object fieldToColumn(Object value) { return value; }
            @Override public <T> T columnToField(ResultSet rs, int index, Class<T> type) {
                return type.cast(42L);
            }
        });
        assertEquals(42L, executor.selectOne(sql, null, Number.class));
        assertEquals(42L, executor.selectOne(sql, null, Amount.class).amount);
        Map<String, ? extends Number> row = executor.selectOne(sql, null, mapType);
        assertEquals(42L, row.get("AMOUNT"));
    }

    @Test
    void resolvesInheritedVariablesAcrossSuperclassChain() {
        String sql = "select cast(7 as bigint) as \"value\"";
        assertEquals(7, executor.selectOne(sql, null, IntBox.class).value);
        assertEquals(7, executor.selectOne(sql, null, Leaf.class).value);
        Mid<Integer> mid = executor.selectOne(sql, null, new TypeRef<Mid<Integer>>() {}.type());
        assertEquals(7, mid.value);
    }

    @Test
    void sameVariableNameInDifferentDeclarationsDoesNotConflateFieldTypes() {
        Shadow<String> row = executor.selectOne("select 7 as \"value\", 8 as other", null,
                new TypeRef<Shadow<String>>() {}.type());
        assertEquals(7L, row.value);
        assertEquals("8", row.other);
    }

    @Test
    void concurrentSpecializationsKeepTheirOwnTargetTypesAndResultBuffers() {
        var strings = new TypeRef<Box<String>>() {}.type();
        var longs = new TypeRef<Box<Long>>() {}.type();
        IntStream.range(0, 48).parallel().forEach(i -> {
            boolean asString = i % 2 == 0;
            Box<?> row = executor.selectOne("select cast(? as int) as \"value\"",
                    new Object[]{i}, asString ? strings : longs);
            assertEquals(asString ? String.valueOf(i) : Long.valueOf(i), row.value());
        });
    }

    @Test
    void resolvesUpperBoundsAndParameterizedConstructorArguments() {
        String sql = "select 7 as \"value\"";
        assertEquals(7L, executor.selectOne(sql, null, Bounded.class).value);
        Bounded<?> bounded = executor.selectOne(sql, null, new TypeRef<Bounded<?>>() {}.type());
        assertEquals(7L, bounded.value);
        Box<? extends Long> longs = executor.selectOne(sql, null, new TypeRef<Box<? extends Long>>() {}.type());
        assertEquals(7L, longs.value());
        Box<String> strings = executor.selectOne(sql, null, new TypeRef<Box<String>>() {}.type());
        assertEquals("7", strings.value());
    }

    @Reflect
    public record Counts(int count, Integer optional) {}

    @Reflect
    public record Code(char code, Character optional) {}

    @Test
    void characterColumnsRequireOneCharacterAndKeepNullDefaults() {
        assertEquals('A', executor.selectOne("select 'A'", null, char.class));
        assertEquals('汉', executor.selectOne("select '汉'", null, Character.class));
        assertEquals(new Code('\0', null), executor.selectOne("select null as code, null as optional", null, Code.class));
        assertEquals(new Code('Y', 'N'), executor.selectOne("select 'Y' as code, 'N' as optional", null, Code.class));
        assertThrows(SqlExecutorException.class, () -> executor.selectOne("select 'abc'", null, Character.class));
    }

    @Reflect
    public record Replaceable(int amount) {}

    @Test
    void aliasesFollowReplacementsEvenWhenReflectorImplementationClassIsUnchanged() {
        var original = ReflectorRegistry.get(Replaceable.class);
        try {
            for (String alias : List.of("first_amount", "second_amount", "first_amount")) {
                ReflectorRegistry.register(Replaceable.class, withAlias(original, alias));
                assertEquals(new Replaceable(7), executor.selectOne("select 7 as \"" + alias + "\"", null, Replaceable.class));
                // H2 folds unquoted labels to uppercase, which is not an exact alias match.
                assertEquals(new Replaceable(0), executor.selectOne("select 7 as " + alias, null, Replaceable.class));
            }
        } finally {
            ReflectorRegistry.register(Replaceable.class, original);
        }
        assertEquals(new Replaceable(0), executor.selectOne("select 7 as \"first_amount\"", null, Replaceable.class));
    }

    @SuppressWarnings("unchecked")
    private static Reflector<Replaceable> withAlias(Reflector<Replaceable> original, String alias) {
        return (Reflector<Replaceable>) Proxy.newProxyInstance(Replaceable.class.getClassLoader(),
                new Class<?>[]{Reflector.class}, (proxy, method, args) -> {
                    Object result = method.invoke(original, args);
                    if (result instanceof FieldInfo field) {
                        return new FieldInfo(field.name(), field.type(), field.modifiers(), alias, field.annotations());
                    }
                    return result;
                });
    }

    @Reflect
    public static final class Hybrid {
        public final Number count;
        public boolean active = true;
        public Integer optional = 5;

        public Hybrid(long count) {
            this.count = count;
        }
    }

    @Test
    void usesConstructorParameterTypeAndDefaultsNullPrimitivesOnly() {
        String sql = "select 7 as count, true as active, 9 as optional union all select null, null, null";
        assertEquals(List.of(new Counts(7, 9), new Counts(0, null)), executor.selectList(sql, null, Counts.class));
        var rows = executor.selectList(sql, null, Hybrid.class);
        assertEquals(7L, rows.getFirst().count);
        assertEquals(0L, rows.getLast().count);
        assertFalse(rows.getLast().active);
        assertNull(rows.getLast().optional);
        assertEquals(new Counts(0, 1), executor.selectOne("select 1 as optional", null, Counts.class));
    }
}

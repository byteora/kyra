package org.byteora.kyra.orm.dynamic;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ExpressionEvaluatorTest {
    private final DynamicSqlContext context = new DynamicSqlContext(Map.of(
            "id", 9007199254740993L, "other", 9007199254740992L,
            "price", new BigDecimal("10000000000000000.01"),
            "array", new int[]{1}, "list", Arrays.asList(1, null),
            "empty", new int[0], "keys", Map.of(1, true), "ids", List.of(9007199254740993L)));

    private Object eval(String expression) {
        return context.evaluateValue(ExpressionEvaluator.compile(expression));
    }

    @Test
    void numericOperationsKeepIntegralAndDecimalPrecision() {
        assertEquals(false, eval("id == other"));
        assertEquals(true, eval("id > 9007199254740992"));
        assertEquals(9007199254740994L, eval("id + 1"));
        assertEquals(new BigInteger("9223372036854775808"), eval("9223372036854775807 + 1"));
        assertEquals(true, eval("9223372036854775808 > 9223372036854775807"));
        assertEquals(false, eval("price == 10000000000000000.00"));
        assertEquals(new BigDecimal("10000000000000000.02"), eval("price + 0.01"));
        assertEquals("order-1", eval("'order-' + 1"));
        assertEquals(true, eval("'not' == 'not' and '(' == '('"));
    }

    @Test
    void negativeLiteralsAndSubtractionDoNotResolveAsMissingParameters() {
        assertEquals(true, eval("-1 < 0 and -1 != null"));
        assertEquals(Long.MIN_VALUE, eval("-9223372036854775808"));
        assertEquals(new BigInteger("-9223372036854775809"), eval("-9223372036854775808 - 1"));
        assertEquals(1L, eval("id-other"));
        assertEquals(-1L, eval("-(id - other)"));
        assertEquals(new BigDecimal("10000000000000000.00"), eval("price - 0.01"));
        var sql = SqlNodes.mixed(SqlNodes.ifNode("status == -1", SqlNodes.text("where n > ")),
                SqlNodes.bind("n", "status + -2"), SqlNodes.text("#{n}"));
        var result = DynamicSqlRenderer.render(sql, Map.of("status", -1));
        assertEquals("where n > ?", result.getSql());
        assertArrayEquals(new Object[]{-3L}, DynamicSqlArgumentResolver.resolve(result));
    }

    @Test
    void scientificLiteralsRetainPrecisionAndRejectMissingExponentDigits() {
        assertEquals(true, eval("1e-400 > 0 and -2.5E+2 == -250"));
        assertEquals(new BigDecimal("10000000000000000.02"), eval("price + 1e-2"));
        assertEquals(true, eval("array.contains(+1)"));
        for (String broken : List.of("1e", "1e+", "2E-", "id -", "1.2.3")) {
            assertThrows(IllegalArgumentException.class, () -> ExpressionEvaluator.compile(broken), broken);
        }
    }

    @Test
    void collectionPredicatesUseTheSameEqualityAndRespectNullArguments() {
        assertEquals(true, eval("list.contains(1) and array.contains(1) and keys.contains(1)"));
        assertEquals(true, eval("list.contains(null) and not array.contains(null)"));
        assertEquals(false, eval("ids.contains(other)"));
        assertEquals(true, eval("not empty and empty.isEmpty() and array"));
    }

    @Test
    void explicitNamesOverridePositionalAliasesEvenWhenNull() {
        for (String name : List.of("arg1", "param2")) {
            for (Object first : new Object[]{1, null}) {
                var params = MapperParameters.build(new String[]{name, "second"}, new Object[]{first, 2});
                var bound = DynamicSqlRenderer.render(SqlNodes.text("#{" + name + "}, #{second}, #{arg0}"), params);
                assertArrayEquals(new Object[]{first, 2, first}, DynamicSqlArgumentResolver.resolve(bound));
            }
        }
    }
}

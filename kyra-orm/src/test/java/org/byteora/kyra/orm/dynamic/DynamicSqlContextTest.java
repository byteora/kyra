package org.byteora.kyra.orm.dynamic;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

class DynamicSqlContextTest {
    @Test
    void conditionsAndBindingsUseTheSameMapFallbackAndScopeRules() {
        Map<String, Object> values = Map.of("_parameter", Map.of("a", 1, "b", 2));
        var context = new DynamicSqlContext(values);
        assertEquals(2, context.resolveValue("size()"));
        var sql = DynamicSqlRenderer.render(SqlNodes.text("select #{size()}"), values);
        assertArrayEquals(new Object[]{2}, DynamicSqlArgumentResolver.resolve(sql));
        Map<String, Object> explicit = Map.of("_parameter", Map.of("size()", 8));
        assertEquals(8, PropertyAccess.resolve(explicit, "size()"));
        assertEquals(8, new DynamicSqlContext(explicit).resolveValue("size()"));
    }

    @Test
    void collidingExpressionHashesDoNotShareValues() {
        Map<String, Object> bindings = Map.of("Aa", Map.of("id", 1), "BB", Map.of("id", 2));
        assertEquals("Aa.id".hashCode(), "BB.id".hashCode());
        for (int i = 0; i < 3; i++) {
            assertEquals(1, PropertyAccess.resolve(bindings, "Aa.id"));
            assertEquals(2, PropertyAccess.resolve(bindings, "BB.id"));
        }
    }

    @Test
    void cacheReusesTemplatePathsButNotRuntimeAliases() {
        var node = SqlNodes.foreach("items", "item", null, "(", ")", ",", SqlNodes.text("#{item.id}"));
        var bound = DynamicSqlRenderer.render(node, Map.of("items", List.of(Map.of("id", 1), Map.of("id", 2))));
        assertArrayEquals(new Object[]{1, 2}, DynamicSqlArgumentResolver.resolve(bound));
        assertSame(DynamicSqlContext.splitPath("item.id"), DynamicSqlContext.splitPath("item.id"));
        for (String alias : bound.getBindings()) {
            assertNotSame(DynamicSqlContext.splitPath(alias), DynamicSqlContext.splitPath(alias));
        }
    }
}

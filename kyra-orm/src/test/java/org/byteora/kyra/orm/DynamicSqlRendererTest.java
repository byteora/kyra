package org.byteora.kyra.orm;

import org.byteora.kyra.orm.dynamic.DynamicSqlArgumentResolver;
import org.byteora.kyra.orm.dynamic.DynamicSqlNode;
import org.byteora.kyra.orm.dynamic.DynamicSqlRenderer;
import org.byteora.kyra.orm.dynamic.MapperParameters;
import org.byteora.kyra.orm.dynamic.SqlNodes;
import org.byteora.kyra.orm.runtime.BoundSql;
import org.byteora.kyra.core.annotation.Reflect;
import org.byteora.kyra.core.runtime.GeneratedReflectors;
import org.byteora.kyra.core.runtime.ReflectorRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

public class DynamicSqlRendererTest {
    @BeforeAll
    static void installReflector() {
        ReflectorRegistry.clear();
        ReflectorRegistry.register(User.class, GeneratedReflectors.load(User.class));
    }

    @Test
    void trimMatchesWholeWordsAndPunctuationOnly() {
        for (String field : List.of("order_id", "organization_id", "android_version", "or$code", "color")) {
            var node = SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[]{"OR"},
                    SqlNodes.text(field));
            assertEquals("WHERE " + field, DynamicSqlRenderer.render(node, Map.of()).getSql());
        }
        var where = SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[0],
                SqlNodes.text("aNd(order_id = #{id})"));
        assertEquals("WHERE (order_id = ?)", DynamicSqlRenderer.render(where, Map.of("id", 1)).getSql());
        var set = SqlNodes.trim("SET", null, new String[0], new String[]{","}, SqlNodes.text("amount = #{n},"));
        assertEquals("SET amount = ?", DynamicSqlRenderer.render(set, Map.of("n", 1)).getSql());
    }

    @Test
    void topLevelRebindingKeepsEarlierPlaceholdersAndNestedPaths() {
        var root = SqlNodes.mixed(
                SqlNodes.text("select #{n}, #{user.name}, "),
                SqlNodes.bind("n", "n + 1"),
                SqlNodes.bind("user", "other"),
                SqlNodes.text("#{n}, #{user.name}, "),
                SqlNodes.bind("n", "n + 1"),
                SqlNodes.bind("user", "null"),
                SqlNodes.text("#{n}, #{user.name}"));
        var bound = DynamicSqlRenderer.render(root, Map.of("n", 2, "user", Map.of("name", "before"),
                "other", Map.of("name", "after")));
        assertEquals("select ?, ?, ?, ?, ?, ?", bound.getSql());
        assertArrayEquals(new Object[]{2, "before", 3L, "after", 4L, null}, DynamicSqlArgumentResolver.resolve(bound));
    }

    @Test
    void filteredArrayLoopRetainsOnlyValuesActuallyBoundToJdbc() {
        int[] input = new int[1000];
        input[999] = 42;
        var root = SqlNodes.foreach("items", "value", "index", "(", ")", ",",
                SqlNodes.ifNode("value > 0", SqlNodes.text("#{value}, #{value}")));
        var bound = DynamicSqlRenderer.render(root, Map.of("items", input));
        assertArrayEquals(new Object[]{42, 42}, DynamicSqlArgumentResolver.resolve(bound));
        assertEquals(2, bound.getValues().size(), "original array plus one captured value");
    }

    @Test
    void foreachBindCapturesEachValueWithoutOverwritingOuterBindings() {
        var root = SqlNodes.mixed(SqlNodes.text("#{pattern}, "),
                SqlNodes.foreach("items", "name", "idx", "(", ")", ", ", SqlNodes.mixed(
                        SqlNodes.bind("pattern", "'%' + name + '%'"),
                        SqlNodes.text("#{idx}, #{pattern}"),
                        SqlNodes.bind("pattern", "name"),
                        SqlNodes.text(", #{pattern}"))),
                SqlNodes.text(", #{pattern}"));
        var bound = DynamicSqlRenderer.render(root, Map.of("items", List.of("foo", "bar"), "pattern", "outside"));
        assertArrayEquals(new Object[]{"outside", 0, "%foo%", "foo", 1, "%bar%", "bar", "outside"},
                DynamicSqlArgumentResolver.resolve(bound));
    }

    @Test
    void nestedForeachRestoresShadowedBindingsAndSkipsEmptyFragments() {
        var root = SqlNodes.foreach("groups", "group", null, "(", ")", ", ", SqlNodes.mixed(
                SqlNodes.bind("name", "group.name"),
                SqlNodes.text("#{name}, "),
                SqlNodes.foreach("group.items", "item", null, "(", ")", ", ", SqlNodes.mixed(
                        SqlNodes.bind("name", "item"),
                        SqlNodes.ifNode("name != null", SqlNodes.text("#{name}")))),
                SqlNodes.text(", #{name}")));
        var group = Map.of("name", "outer", "items", java.util.Arrays.asList(null, "a", null, "b"));
        var bound = DynamicSqlRenderer.render(root, Map.of("groups", List.of(group)));
        assertEquals("(?, (?, ?), ?)", bound.getSql());
        assertArrayEquals(new Object[]{"outer", "a", "b", "outer"}, DynamicSqlArgumentResolver.resolve(bound));
    }

    @Test
    void rendersIfAndWhereNodes() {
        DynamicSqlNode root = SqlNodes.mixed(
                SqlNodes.text("select * from user "),
                SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[0],
                        SqlNodes.mixed(
                                SqlNodes.ifNode("id != null", SqlNodes.text(" and id = #{id}")),
                                SqlNodes.ifNode("user.name != null and user.name != ''", SqlNodes.text(" and name = #{user.name}"))
                        ))
        );

        BoundSql boundSql = DynamicSqlRenderer.render(root, MapperParameters.build(
                new String[]{"id", "user"},
                new Object[]{1L, new User("Neo", 18)}
        ));

        assertEquals("select * from user WHERE id = ? and name = ?", boundSql.getSql());
        assertArrayEquals(new Object[]{1L, "Neo"}, DynamicSqlArgumentResolver.resolve(boundSql));
    }

    @Test
    void ifExpressionShouldConsumeRightSideWhenLeftSideIsFalse() {
        DynamicSqlNode root = SqlNodes.mixed(
                SqlNodes.text("select * from user "),
                SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[0],
                        SqlNodes.ifNode("user.name != null and user.name != ''", SqlNodes.text(" and name = #{user.name}")))
        );

        BoundSql boundSql = DynamicSqlRenderer.render(root, MapperParameters.build(
                new String[]{"user"},
                new Object[]{new User(null, 18)}
        ));

        assertEquals("select * from user", boundSql.getSql());
        assertArrayEquals(new Object[0], DynamicSqlArgumentResolver.resolve(boundSql));
    }

    @Test
    void ifExpressionShouldSupportSizeAndIsEmptyMethods() {
        DynamicSqlNode root = SqlNodes.mixed(
                SqlNodes.text("select * from user "),
                SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[0],
                        SqlNodes.mixed(
                                SqlNodes.ifNode("ids != null and ids.size() > 0", SqlNodes.text(" and 2 = 2")),
                                SqlNodes.ifNode("emptyIds != null and emptyIds.isEmpty()", SqlNodes.text(" and 1 = 1"))
                        ))
        );

        BoundSql boundSql = DynamicSqlRenderer.render(root, Map.of(
                "ids", List.of(7),
                "emptyIds", List.of(),
                "_parameter", Map.of("ids", List.of(7), "emptyIds", List.of())
        ));

        assertEquals("select * from user WHERE 2 = 2 and 1 = 1", boundSql.getSql());
        assertArrayEquals(new Object[0], DynamicSqlArgumentResolver.resolve(boundSql));
    }

    @Test
    void ifExpressionShouldSupportLengthAndContainsMethods() {
        DynamicSqlNode root = SqlNodes.mixed(
                SqlNodes.text("select * from user "),
                SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[0],
                        SqlNodes.mixed(
                                SqlNodes.ifNode("name != null and name.length() > 0", SqlNodes.text(" and 3 = 3")),
                                SqlNodes.ifNode("ids.contains(7)", SqlNodes.text(" and 4 = 4")),
                                SqlNodes.ifNode("name.contains('eo')", SqlNodes.text(" and 5 = 5"))
                        ))
        );

        BoundSql boundSql = DynamicSqlRenderer.render(root, Map.of(
                "name", "Neo",
                "ids", List.of(7, 8),
                "_parameter", Map.of("name", "Neo", "ids", List.of(7, 8))
        ));

        assertEquals("select * from user WHERE 3 = 3 and 4 = 4 and 5 = 5", boundSql.getSql());
        assertArrayEquals(new Object[0], DynamicSqlArgumentResolver.resolve(boundSql));
    }

    @Test
    void ifExpressionShouldSupportEnumOrdinalMethod() {
        DynamicSqlNode root = SqlNodes.mixed(
                SqlNodes.text("select * from user "),
                SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[0],
                        SqlNodes.ifNode("status != null and status.ordinal() == 1", SqlNodes.text(" and 6 = 6")))
        );

        BoundSql boundSql = DynamicSqlRenderer.render(root, Map.of(
                "status", UserStatus.ACTIVE,
                "_parameter", Map.of("status", UserStatus.ACTIVE)
        ));

        assertEquals("select * from user WHERE 6 = 6", boundSql.getSql());
        assertArrayEquals(new Object[0], DynamicSqlArgumentResolver.resolve(boundSql));
    }

    @Test
    void ifExpressionShouldSupportEnumNameMethod() {
        DynamicSqlNode root = SqlNodes.mixed(
                SqlNodes.text("select * from user "),
                SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[0],
                        SqlNodes.ifNode("status != null and status.name() == 'ACTIVE'", SqlNodes.text(" and 7 = 7")))
        );

        BoundSql boundSql = DynamicSqlRenderer.render(root, Map.of(
                "status", UserStatus.ACTIVE,
                "_parameter", Map.of("status", UserStatus.ACTIVE)
        ));

        assertEquals("select * from user WHERE 7 = 7", boundSql.getSql());
        assertArrayEquals(new Object[0], DynamicSqlArgumentResolver.resolve(boundSql));
    }

    @Test
    void rendersForeachChooseAndBind() {
        DynamicSqlNode root = SqlNodes.mixed(
                SqlNodes.bind("pattern", "'%' + name + '%'"),
                SqlNodes.text("select * from user "),
                SqlNodes.choose(
                        new org.byteora.kyra.orm.dynamic.WhenSqlNode[]{
                                SqlNodes.when("ids != null", SqlNodes.mixed(
                                        SqlNodes.text("where id in "),
                                        SqlNodes.foreach("ids", "item", "idx", "(", ")", ", ", SqlNodes.text("#{item}"))
                                ))
                        },
                        SqlNodes.text("where name like #{pattern}")
                )
        );

        BoundSql listSql = DynamicSqlRenderer.render(root, Map.of("ids", List.of(1, 2, 3), "_parameter", Map.of("ids", List.of(1, 2, 3))));
        assertEquals("select * from user where id in (?, ?, ?)", listSql.getSql());
        assertArrayEquals(new Object[]{1, 2, 3}, DynamicSqlArgumentResolver.resolve(listSql));

        BoundSql bindSql = DynamicSqlRenderer.render(root, MapperParameters.build(new String[]{"name"}, new Object[]{"Keanu"}));
        assertEquals("select * from user where name like ?", bindSql.getSql());
        assertArrayEquals(new Object[]{"%Keanu%"}, DynamicSqlArgumentResolver.resolve(bindSql));
    }

    @Test
    void staticStatementShouldResolveFreshValuesPerCall() {
        DynamicSqlNode root = SqlNodes.mixed(
                SqlNodes.text("select * from user where id = #{id}")
        );

        BoundSql first = DynamicSqlRenderer.render(root, MapperParameters.build(new String[]{"id"}, new Object[]{1L}));
        BoundSql second = DynamicSqlRenderer.render(root, MapperParameters.build(new String[]{"id"}, new Object[]{2L}));

        assertEquals("select * from user where id = ?", first.getSql());
        assertEquals("select * from user where id = ?", second.getSql());
        assertArrayEquals(new Object[]{1L}, DynamicSqlArgumentResolver.resolve(first));
        assertArrayEquals(new Object[]{2L}, DynamicSqlArgumentResolver.resolve(second));
    }

    @Test
    void quotedDollarTextDoesNotDisableStaticTemplateReuse() {
        var root = SqlNodes.mixed(SqlNodes.text("select '${literal}', "),
                SqlNodes.mixed(SqlNodes.text("#{id} /* ${ignored} */")));
        var results = IntStream.range(0, 128).parallel()
                .mapToObj(id -> DynamicSqlRenderer.render(root, Map.of("id", (Object) id))).toList();
        for (int i = 0; i < results.size(); i++) {
            var sql = results.get(i);
            assertEquals("select '${literal}', ? /* ${ignored} */", sql.getSql());
            assertSame(results.getFirst().getBindings(), sql.getBindings());
            assertArrayEquals(new Object[]{i}, DynamicSqlArgumentResolver.resolve(sql));
        }
    }

    @Test
    void dollarPlaceholderShouldStillBeSubstitutedInline() {
        DynamicSqlNode root = SqlNodes.mixed(
                SqlNodes.text("select * from ${table} where id = #{id}")
        );

        BoundSql boundSql = DynamicSqlRenderer.render(root, MapperParameters.build(
                new String[]{"table", "id"},
                new Object[]{"user", 9L}
        ));

        assertEquals("select * from user where id = ?", boundSql.getSql());
        assertArrayEquals(new Object[]{9L}, DynamicSqlArgumentResolver.resolve(boundSql));
    }

    @Reflect
    public static final class User {
        private final String name;
        private final int age;

        public User(String name, int age) {
            this.name = name;
            this.age = age;
        }

        public String getName() {
            return name;
        }

        public int getAge() {
            return age;
        }
    }

    enum UserStatus {
        INACTIVE,
        ACTIVE
    }
}

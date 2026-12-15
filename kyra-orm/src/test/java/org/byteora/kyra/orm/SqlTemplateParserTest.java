package org.byteora.kyra.orm;

import org.byteora.kyra.orm.dynamic.DynamicSqlRenderer;
import org.byteora.kyra.orm.dynamic.SqlNodes;
import org.byteora.kyra.orm.runtime.BoundSql;
import org.byteora.kyra.orm.xml.SqlTemplateParser;
import org.byteora.kyra.orm.xml.XmlParseException;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlTemplateParserTest {
    @Test
    void replacesHashPlaceholdersWithJdbcPlaceholders() {
        BoundSql boundSql = SqlTemplateParser.parse("select * from user where id = #{id} and user_name = #{user.userName}");

        assertEquals("select * from user where id = ? and user_name = ?", boundSql.getSql());
        assertEquals(List.of("id", "user.userName"), boundSql.getBindings());
    }

    @Test
    void keepsLiteralsAndLineBreaksThroughCompilationAndRendering() throws SQLException {
        String source = "  select   length('a  b'), 'it''s  #{literal}', '${name}', "
                + "1 -- #{ignored} ${name}\r\n  + #{amount} /* ${name}  #{ignored} */   ";
        String fragment = SqlTemplateParser.compactFragment(source, true, true);
        BoundSql bound = DynamicSqlRenderer.render(SqlNodes.text(fragment), Map.of("amount", 2, "name", "wrong"));
        assertEquals(List.of("amount"), bound.getBindings());
        assertEquals(SqlTemplateParser.parse(source).getSql(), bound.getSql());
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:sqltext");
             var statement = connection.prepareStatement(bound.getSql())) {
            statement.setInt(1, 2);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(4, rows.getInt(1));
                assertEquals("it's  #{literal}", rows.getString(2));
                assertEquals("${name}", rows.getString(3));
                assertEquals(3, rows.getInt(4));
            }
        }
    }

    @Test
    void lineCommentsCannotConsumeDynamicSeparatorsOrFollowingBindings() {
        var root = SqlNodes.mixed(
                SqlNodes.text("select "),
                SqlNodes.foreach("ids", "id", null, "", "", ",", SqlNodes.text("#{id} -- item\n")),
                SqlNodes.trim("WHERE", null, new String[]{"AND"}, new String[0], SqlNodes.text("AND 1=1 -- ok\n")),
                SqlNodes.text(" AND 2=#{two}"));
        var bound = DynamicSqlRenderer.render(root, Map.of("ids", List.of(1, 2), "two", 2));
        assertEquals("select ? -- item\n,? -- item\nWHERE 1=1 -- ok\n AND 2=?", bound.getSql());
        assertEquals(3, bound.getBindings().size());
    }

    @Test
    void whereAndSetRemoveOverridesAdjacentToCommentsWithoutChangingLiterals() throws SQLException {
        var root = SqlNodes.mixed(SqlNodes.text("update reports "),
                SqlNodes.trim("SET", null, new String[0], new String[]{","},
                        SqlNodes.text("label = '/* not a comment */ -- ,', amount = #{amount}, /* keep */ -- end\n")),
                SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[0],
                        SqlNodes.text("/* first */ -- filter\n AND id = #{id}")));
        var bound = DynamicSqlRenderer.render(root, Map.of("amount", 8, "id", 1));
        assertEquals(List.of("amount", "id"), bound.getBindings());
        assertTrue(bound.getSql().contains("/* keep */ -- end\n"), bound::getSql);
        assertTrue(bound.getSql().contains("/* first */ -- filter\n"), bound::getSql);
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:trimComments");
             var statement = connection.createStatement()) {
            statement.execute("create table reports(id int, label varchar, amount int)");
            statement.execute("insert into reports(id) values(1),(2)");
            try (var update = connection.prepareStatement(bound.getSql())) {
                update.setInt(1, 8);
                update.setInt(2, 1);
                assertEquals(1, update.executeUpdate());
            }
            try (var result = statement.executeQuery("select label, amount from reports where id=1")) {
                assertTrue(result.next());
                assertEquals("/* not a comment */ -- ,", result.getString(1));
                assertEquals(8, result.getInt(2));
            }
        }
    }

    @Test
    void commentsAloneDoNotGenerateClausesOrLoopSeparators() {
        var root = SqlNodes.mixed(SqlNodes.text("select "),
                SqlNodes.foreach("ids", "id", null, "", "", ", ", SqlNodes.mixed(
                        SqlNodes.text("/* item */ "), SqlNodes.ifNode("id > 0", SqlNodes.text("#{id}")))),
                SqlNodes.trim("WHERE", null, new String[]{"AND"}, new String[0],
                        SqlNodes.text("/* outer /* nested */ */ -- nothing\n")));
        var bound = DynamicSqlRenderer.render(root, Map.of("ids", List.of(0, 1, 0, 2, 0)));
        assertEquals("select /* item */ ?, /* item */ ?", bound.getSql());
        assertEquals(2, bound.getBindings().size());
    }

    @Test
    void repeatedOverridesAreRemovedAcrossComments() throws SQLException {
        var root = SqlNodes.mixed(SqlNodes.text("update reports "),
                SqlNodes.trim("SET", null, new String[0], new String[]{","},
                        SqlNodes.text("label = 'AND', /* keep */ ,")),
                SqlNodes.trim("WHERE", null, new String[]{"AND", "OR"}, new String[0],
                        SqlNodes.text("AND /* reason */ OR id = #{id}")));
        var bound = DynamicSqlRenderer.render(root, Map.of("id", 1));
        assertEquals("update reports SET label = 'AND' /* keep */WHERE /* reason */ id = ?", bound.getSql());
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:repeatedTrim");
             var statement = connection.createStatement()) {
            statement.execute("create table reports(id int, label varchar)");
            statement.execute("insert into reports values(1, null)");
            try (var update = connection.prepareStatement(bound.getSql())) {
                update.setInt(1, 1);
                assertEquals(1, update.executeUpdate());
            }
        }
    }

    @Test
    void closingBracesInQuotedSubstitutionStringsDoNotEndTheExpression() {
        String source = "select ${'1 /* } */' + ' + 2'}, ${\"3 /* } */\"}, #{n}";
        var bound = DynamicSqlRenderer.render(SqlNodes.text(source), Map.of("n", 42));
        assertEquals("select 1 /* } */ + 2, 3 /* } */, ?", bound.getSql());
        assertEquals(List.of("n"), bound.getBindings());
        String escaped = "select ${'4 /* \\'  } */'},   #{n}";
        String compact = SqlTemplateParser.compactFragment(escaped, true, true);
        assertEquals("select 4 /* '  } */, ?",
                DynamicSqlRenderer.render(SqlNodes.text(compact), Map.of("n", 42)).getSql());
        assertThrows(IllegalArgumentException.class, () -> SqlNodes.text("select ${'abc}'"));
    }

    @Test
    void skipsQuotedIdentifiersAndDialectLiteralsButBindsArrayElements() {
        String spans = "\"a  -- b\", `a  b`, [a  b], $tag$#{ignored}  x$tag$, q'[a'  b]', "
                + "/* outer /* nested */ #{ignored} */ 'unclosed #{'";
        var bound = DynamicSqlRenderer.render(SqlNodes.text("select   " + spans + ", ARRAY[#{id}]"), Map.of("id", 3));
        assertEquals("select " + spans + ", ARRAY[?]", bound.getSql());
        assertEquals(List.of("id"), bound.getBindings());
        assertThrows(XmlParseException.class, () -> SqlTemplateParser.parse("select #{"));
        assertThrows(XmlParseException.class, () -> SqlTemplateParser.parse("select #{ }"));
    }
}

package org.byteora.kyra.orm.xml;

import org.byteora.kyra.orm.runtime.BoundSql;
import org.byteora.kyra.orm.runtime.internal.SqlText;

import java.util.ArrayList;
import java.util.List;

public final class SqlTemplateParser {
    private SqlTemplateParser() {
    }

    /** Extracts ordered bindings and compacts whitespace outside quoted text and comments. */
    public static BoundSql parse(String rawSql) {
        List<String> bindings = new ArrayList<>();
        String sql = compact(rawSql, true, true, bindings);
        return new BoundSql(sql, bindings);
    }

    /** Compacts generated mapper constants without resolving placeholders before rendering. */
    public static String compactFragment(String text, boolean trimLeading, boolean trimTrailing) {
        return compact(text, trimLeading, trimTrailing, null);
    }

    private static String compact(String rawSql, boolean trimLeading, boolean trimTrailing, List<String> bindings) {
        int length = rawSql.length();
        StringBuilder sql = new StringBuilder(length);
        boolean pendingSpace = false;
        int index = 0;
        while (index < length) {
            char ch = rawSql.charAt(index);
            if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\f') {
                pendingSpace = true;
                index++;
                continue;
            }
            if (pendingSpace && (!trimLeading || !sql.isEmpty())) {
                sql.append(' ');
            }
            pendingSpace = false;
            int endOfSpan = bindings == null && ch == '$' && rawSql.startsWith("${", index)
                    ? SqlText.substitutionEnd(rawSql, index) : SqlText.verbatimEnd(rawSql, index);
            if (endOfSpan > index) {
                sql.append(rawSql, index, endOfSpan);
                index = endOfSpan;
            } else if (bindings != null && ch == '#' && rawSql.startsWith("#{", index)) {
                int end = rawSql.indexOf('}', index + 2);
                if (end < 0) {
                    throw new XmlParseException("Unclosed placeholder in sql: " + rawSql);
                }
                String expression = rawSql.substring(index + 2, end).trim();
                if (expression.isEmpty()) {
                    throw new XmlParseException("Empty placeholder in sql: " + rawSql);
                }
                bindings.add(expression);
                sql.append('?');
                index = end + 1;
            } else {
                sql.append(ch);
                index++;
            }
        }
        if (pendingSpace && !trimTrailing) {
            sql.append(' ');
        }
        return sql.toString();
    }
}

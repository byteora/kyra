package org.byteora.kyra.orm.runtime.internal;

/** Shared lexical boundaries for SQL templates and count rewriting. Offsets are exclusive. */
public final class SqlText {
    private SqlText() {}

    /** Skip whitespace and ordinary comments, but keep executable MySQL/MariaDB comments. */
    public static int contentStart(String sql) {
        int i = 0;
        while (i < sql.length()) {
            if (Character.isWhitespace(sql.charAt(i))) i++;
            else if (commentAt(sql, i)) i = verbatimEnd(sql, i);
            else break;
        }
        return i;
    }

    /** Exclusive end of the last non-comment token of a trimmed fragment. */
    public static int contentEnd(String sql, int start) {
        if (!sql.endsWith("*/") && !sql.contains("--")) return sql.length();
        int end = start;
        for (int i = start; i < sql.length();) {
            int next = verbatimEnd(sql, i);
            if (next == i) next++;
            if (!Character.isWhitespace(sql.charAt(i)) && !commentAt(sql, i)) end = next;
            i = next;
        }
        return end;
    }

    private static boolean commentAt(String sql, int i) {
        return sql.startsWith("--", i) || sql.startsWith("/*", i)
                && !sql.startsWith("/*!", i) && !sql.startsWith("/*M!", i);
    }

    /** A trimmed fragment must not comment out the next separator, suffix or SQL node. */
    public static String terminateLineComment(String fragment) {
        if (!fragment.contains("--")) return fragment;
        for (int i = 0; i < fragment.length();) {
            int end = verbatimEnd(fragment, i);
            if (end == fragment.length() && fragment.startsWith("--", i)
                    && !fragment.endsWith("\n") && !fragment.endsWith("\r")) {
                return fragment + '\n';
            }
            i = end > i ? end : i + 1;
        }
        return fragment;
    }

    /** Returns start for ordinary SQL; a quoted span may continue beyond this XML fragment. */
    public static int verbatimEnd(String sql, int start) {
        char c = sql.charAt(start);
        int end;
        switch (c) {
            case '\'', '"', '`' -> end = quotedEnd(sql, start + 1, c,
                    c == '\'' && start > 0 && (sql.charAt(start - 1) == 'E' || sql.charAt(start - 1) == 'e'));
            case '[' -> {
                // SQL Server identifiers, but not array subscripts or ARRAY[...] constructors.
                if (start > 0 && (wordChar(sql.charAt(start - 1)) || sql.charAt(start - 1) == ']')) return start;
                end = quotedEnd(sql, start + 1, ']', false);
            }
            case '-' -> {
                if (!sql.startsWith("--", start)) return start;
                end = start + 2;
                while (end < sql.length() && sql.charAt(end) != '\n' && sql.charAt(end) != '\r') end++;
                if (sql.startsWith("\r\n", end)) return end + 2;
                return end < sql.length() ? end + 1 : end;
            }
            case '/' -> {
                if (!sql.startsWith("/*", start)) return start;
                end = blockCommentEnd(sql, start + 2);
            }
            case '$' -> {
                if (sql.startsWith("${", start) || start > 0 && wordChar(sql.charAt(start - 1))) return start;
                end = dollarQuotedEnd(sql, start);
                if (end < 0) return start;
            }
            case 'q', 'Q' -> {
                if (!sql.startsWith("'", start + 1) || start > 0 && wordChar(sql.charAt(start - 1))) return start;
                end = oracleQuotedEnd(sql, start + 2);
            }
            default -> { return start; }
        }
        return end < 0 ? sql.length() : end;
    }

    /** Exclusive end of a ${...} substitution; expression strings use backslash escapes. */
    public static int substitutionEnd(String sql, int start) {
        for (int i = start + 2; i < sql.length();) {
            char c = sql.charAt(i++);
            if (c == '}') return i;
            if (c == '\'' || c == '"') {
                i = quotedEnd(sql, i, c, true);
                if (i < 0) return -1;
            }
        }
        return -1;
    }

    public static int quotedEnd(String sql, int i, char quote, boolean escapes) {
        while (i < sql.length()) {
            char c = sql.charAt(i++);
            if (c == quote) {
                if (i == sql.length() || sql.charAt(i) != quote) {
                    return i;
                }
                i++;
            } else if (c == '\\' && escapes) {
                i++;
            }
        }
        return -1;
    }

    public static int blockCommentEnd(String sql, int i) {
        int nesting = 1;
        while (i < sql.length()) {
            if (sql.startsWith("*/", i)) {
                if (--nesting == 0) {
                    return i + 2;
                }
                i += 2;
            } else if (sql.startsWith("/*", i)) {
                nesting++;
                i += 2;
            } else {
                i++;
            }
        }
        return -1;
    }

    public static int dollarQuotedEnd(String sql, int start) {
        int i = start + 1;
        while (i < sql.length() && sql.charAt(i) != '$' && wordChar(sql.charAt(i))) {
            i++;
        }
        if (i == sql.length() || sql.charAt(i) != '$') {
            return -1;
        }
        String tag = sql.substring(start, i + 1);
        int close = sql.indexOf(tag, i + 1);
        return close < 0 ? -1 : close + tag.length();
    }

    public static int oracleQuotedEnd(String sql, int delimiter) {
        if (delimiter >= sql.length()) {
            return -1;
        }
        char close = switch (sql.charAt(delimiter)) {
            case '[' -> ']';
            case '{' -> '}';
            case '(' -> ')';
            case '<' -> '>';
            default -> sql.charAt(delimiter);
        };
        int i = sql.indexOf(close + "'", delimiter + 1);
        return i < 0 ? -1 : i + 2;
    }

    public static boolean wordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }
}

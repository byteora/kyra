package org.byteora.kyra.orm.runtime.dialect.impl;

import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.internal.SqlText;

import java.util.Locale;

import static org.byteora.kyra.orm.runtime.internal.SqlText.wordChar;

/** Top-level SELECT boundaries shared by count rewriting and raw pagination. */
public final class CountSqlScanner {
    record Clause(int start, int previousEnd, int argsBefore) {}

    private static final String[] SHARE_LOCK_SUFFIX = {"in", "share", "mode"};

    private final String sql;
    private final DbType db;
    private final boolean mysql;
    private Clause pendingOrder;
    private Clause pendingPage;
    private Clause pendingFor;
    private Clause pendingShareLock;
    private int shareLockWord;
    private Clause locking;
    private boolean with;
    private boolean top;
    private boolean complex;
    private boolean verbatim;
    private int select = -1;
    private boolean inProjection;
    private int projectionColumns;
    private int caseDepth;
    private int distinctEnd = -1;
    private int depth;
    private int end;
    private int args;
    private Clause from;
    private Clause order;
    private Clause paging;

    CountSqlScanner(String sql, DbType db) {
        this.sql = sql;
        this.db = db;
        this.mysql = db == DbType.MYSQL || db == DbType.MARIADB;
    }

    /** The lock clause and its arguments belong after the generated page, never in COUNT. */
    public record PageSource(String body, String lock, int lockArgs) {}

    public static PageSource splitPageSource(String sql, DbType db) {
        var scan = new CountSqlScanner(sql, db);
        if (!scan.scan(-1)) {
            throw new SqlExecutorException("Cannot determine the outer SELECT for pagination");
        }
        if (scan.paging != null || db == DbType.SQLSERVER && scan.top) {
            throw new SqlExecutorException("page(...) cannot be combined with an outer LIMIT, OFFSET, FETCH or TOP");
        }
        if (scan.locking == null) {
            return new PageSource(sql.substring(0, scan.end), "", 0);
        }
        return new PageSource(sql.substring(0, scan.locking.previousEnd()),
                sql.substring(scan.locking.start(), scan.end), scan.args - scan.locking.argsBefore());
    }

    public static String pageSource(String sql, DbType db) {
        var source = splitPageSource(sql, db);
        return source.lock().isEmpty() ? source.body() : source.body() + " " + source.lock();
    }

    static boolean hasOuterOrderBy(String sql, DbType db) {
        var scan = new CountSqlScanner(sql, db);
        return scan.scan(-1) && scan.order != null;
    }

    boolean scan(int expectedArgs) {
        boolean terminated = false;
        for (int i = 0; i < sql.length();) {
            char c = sql.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (sql.startsWith("--", i) || mysql && c == '#' || db == DbType.H2 && sql.startsWith("//", i)) {
                if (mysql && c == '-' && i + 2 < sql.length() && !Character.isWhitespace(sql.charAt(i + 2))) {
                    return false; // May be subtraction followed by a unary minus.
                }
                verbatim = true;
                while (i < sql.length() && sql.charAt(i) != '\n' && sql.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            if (sql.startsWith("/*", i)) {
                verbatim = true;
                // MySQL executable comments can contain clauses and bind markers.
                if (mysql && (sql.startsWith("/*!", i) || sql.startsWith("/*M!", i))) {
                    return false;
                }
                i = SqlText.blockCommentEnd(sql, i + 2);
                if (i < 0) {
                    return false;
                }
                continue;
            }
            if (terminated) {
                return false;
            }
            if (c == ';') {
                terminated = end != 0; // SQL Server also allows ;WITH ...
                i++;
                continue;
            }
            if (pendingFor != null) {
                if (locking == null && (keyword(i, "update") || keyword(i, "share")
                        || keyword(i, "no") || keyword(i, "key"))) {
                    locking = pendingFor;
                }
                pendingFor = null;
            }
            // Match the entire MySQL clause, allowing comments between its words.
            if (pendingShareLock != null) {
                if (!keyword(i, SHARE_LOCK_SUFFIX[shareLockWord])) {
                    pendingShareLock = null;
                } else if (++shareLockWord == SHARE_LOCK_SUFFIX.length) {
                    locking = pendingShareLock;
                    pendingShareLock = null;
                }
            }
            if (pendingPage != null) {
                // OFFSET and FETCH can be ordinary column names. Never truncate a predicate on one.
                if (c == '?' || c == '(' || Character.isDigit(c)
                        || (c == '+' || c == '-') && allowsSignedPageValue(pendingPage)
                        || keyword(i, "all") || keyword(i, "first") || keyword(i, "next")
                        || keyword(i, "null") || keyword(i, "cast") || startsFunction(i)) {
                    paging = pendingPage;
                }
                pendingPage = null;
            }
            int start = i++;
            if (c == '\'' || c == '"' || c == '`' || c == '[' && db != DbType.POSTGRESQL && db != DbType.H2) {
                verbatim = true;
                boolean escapes = mysql || db == DbType.POSTGRESQL && start > 0
                        && (sql.charAt(start - 1) == 'E' || sql.charAt(start - 1) == 'e');
                i = SqlText.quotedEnd(sql, i, c == '[' ? ']' : c, escapes);
            } else if (c == '$' && (db == DbType.POSTGRESQL || db == DbType.H2)) {
                verbatim = true;
                i = SqlText.dollarQuotedEnd(sql, start);
            } else if (db == DbType.ORACLE && (c == 'q' || c == 'Q') && sql.startsWith("'", i)) {
                verbatim = true;
                i = SqlText.oracleQuotedEnd(sql, i + 1);
            } else if (wordChar(c)) {
                while (i < sql.length() && wordChar(sql.charAt(i))) {
                    i++;
                }
                if (depth == 0 && (end == 0 || sql.charAt(end - 1) != '.')) {
                    word(start, i);
                }
                end = i;
                continue;
            } else if (c == '(' || c == '[' && db == DbType.H2) {
                // Even unknown functions may be aggregates or set-returning expressions.
                if (depth++ == 0 && select >= 0 && from == null) {
                    complex = true;
                }
            } else if (c == ')' || c == ']' && db == DbType.H2) {
                if (--depth < 0) {
                    return false;
                }
            } else if (c == ',' && depth == 0 && inProjection && caseDepth == 0) {
                finishProjectionItem(false);
            } else if (c == '?') {
                args++;
            }
            if (i < 0) {
                return false;
            }
            pendingOrder = null;
            end = i;
        }
        if (inProjection) {
            finishProjectionItem(true);
        }
        return depth == 0 && select >= 0 && (expectedArgs < 0 || args == expectedArgs)
                && (order == null || paging == null || order.start() < paging.start());
    }

    private boolean allowsSignedPageValue(Clause clause) {
        // OFFSET is reserved in H2 and PostgreSQL. Elsewhere "offset + ?" may be arithmetic.
        return keyword(clause.start(), "limit")
                || (db == DbType.H2 || db == DbType.POSTGRESQL) && keyword(clause.start(), "offset");
    }

    private boolean keyword(int start, String token) {
        int stop = start + token.length();
        return sql.regionMatches(true, start, token, 0, token.length())
                && (stop == sql.length() || !wordChar(sql.charAt(stop)));
    }

    private boolean startsFunction(int start) {
        // In e.g. WHERE offset IN (?, ?), IN is an operator, not a page-size function.
        if (keyword(start, "in") || keyword(start, "and") || keyword(start, "or")) return false;
        int i = start;
        while (i < sql.length() && wordChar(sql.charAt(i))) i++;
        if (i == start) return false;
        while (i < sql.length() && Character.isWhitespace(sql.charAt(i))) i++;
        return i < sql.length() && sql.charAt(i) == '(';
    }

    private void word(int start, int stop) {
        String token = sql.substring(start, stop).toLowerCase(Locale.ROOT);
        if (select < 0) {
            if (end == 0) {
                with = token.equals("with");
            }
            if (token.equals("select") && (end == 0 || with)) {
                select = start;
                inProjection = db == DbType.H2;
            }
            return;
        }
        if (inProjection) {
            // Simple CASE permits comma-separated WHEN operands without parentheses in H2.
            if (token.equals("case")) caseDepth++;
            if (caseDepth > 0) {
                if (token.equals("end")) caseDepth--;
                return;
            }
            switch (token) {
                case "distinct" -> distinctEnd = stop;
                case "from" -> {
                    // IS [NOT] DISTINCT FROM is part of an expression, not a clause boundary.
                    if (end == distinctEnd) return;
                    finishProjectionItem(true);
                }
                case "where", "group", "having", "window", "qualify", "order", "limit", "offset",
                     "fetch", "union", "intersect", "except", "minus" -> finishProjectionItem(true);
            }
        }
        switch (token) {
            case "from" -> {
                if (from == null) {
                    from = new Clause(start, end, args);
                }
            }
            case "top" -> top |= from == null;
            case "for" -> pendingFor = new Clause(start, end, args);
            case "lock" -> {
                if (mysql && locking == null) {
                    pendingShareLock = new Clause(start, end, args);
                    shareLockWord = 0;
                }
            }
            case "distinct", "distinctrow", "unique", "group", "having", "qualify",
                 "union", "intersect", "except", "minus", "select", "into", "connect" -> complex = true;
            case "by" -> {
                if (pendingOrder != null) {
                    order = pendingOrder;
                }
            }
            case "limit", "offset", "fetch" -> {
                if (end > select + "select".length() && paging == null && locking == null) {
                    pendingPage = new Clause(start, end, args);
                }
            }
        }
        pendingOrder = token.equals("order") ? new Clause(start, end, args) : null;
    }

    private void finishProjectionItem(boolean last) {
        // A trailing * expands to an unknown width, unlike multiplication or COUNT(*).
        if (sql.charAt(end - 1) == '*') {
            projectionColumns = 0;
            inProjection = false;
        } else {
            projectionColumns++;
            inProjection = !last;
        }
    }

    int projectionColumns() {
        return projectionColumns;
    }

    boolean direct() {
        return from != null && !with && !complex && !top;
    }

    int select() {
        return select;
    }

    Clause from() {
        return from;
    }

    String fromClause(Clause cut) {
        String clause = sql.substring(from.start(), cut.previousEnd());
        // Preserve the legacy one-line form only where line breaks cannot affect SQL semantics.
        return verbatim ? clause : clause.replace('\n', ' ').replace('\r', ' ');
    }

    Clause order() {
        return order;
    }

    Clause tail() {
        if (paging != null) return paging;
        return locking != null ? locking : new Clause(end, end, args);
    }

    boolean stripOrder() {
        // Counts remove OFFSET/FETCH. SQL Server then forbids a bare ORDER BY in a derived table.
        return order != null && !top && (db == DbType.SQLSERVER || order.argsBefore() == tail().argsBefore());
    }
}

package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.orm.runtime.SqlExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Array;
import java.sql.SQLException;
import java.sql.Statement;

/** DEBUG samples only values actually bound to JDBC. Never calls application converters. */
final class JdbcSqlLog {
    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultSqlExecutor.class);
    private static final int MAX_ROWS = 3;
    private static final int MAX_PARAMS = 64;
    private static final int MAX_CHARS = 4096;
    private static final JdbcSqlLog DISABLED = new JdbcSqlLog(null, 0);

    private final String sql;
    private final int batchSize;
    private final Object[][] sample;
    private int captured;

    private JdbcSqlLog(String sql, int batchSize) {
        this.sql = sql;
        this.batchSize = batchSize;
        this.sample = new Object[batchSize == 0 ? 1 : Math.min(batchSize, MAX_ROWS)][];
    }

    static JdbcSqlLog start(String sql, int batchSize) {
        return LOGGER.isDebugEnabled() ? new JdbcSqlLog(sql, batchSize) : DISABLED;
    }

    Object[] nextRow(int length) {
        if (this == DISABLED || captured == sample.length) {
            return null;
        }
        var row = new Object[Math.min(length, MAX_PARAMS)];
        sample[captured++] = row;
        return row;
    }

    void success(SqlExecutionContext context, long rows) {
        if (this == DISABLED) {
            return;
        }
        try {
            if (batchSize == 0) {
                LOGGER.debug("Executing SQL mapper={}.{} sql={} rows={}", mapper(context), id(context), preview(), rows);
            } else {
                LOGGER.debug("Executing SQL mapper={}.{} sql={} batchSize={} rows={}",
                        mapper(context), id(context), preview(), batchSize, rows < 0 ? "unknown" : rows);
            }
        } catch (RuntimeException ignored) {
            // A diagnostic failure must not make an already executed statement appear to fail.
        }
    }

    void batchSuccess(SqlExecutionContext context, int[] counts) {
        if (this == DISABLED) {
            return;
        }
        long total = 0;
        for (int count : counts) {
            if (count == Statement.SUCCESS_NO_INFO || count == Statement.EXECUTE_FAILED) {
                total = -1;
                break;
            }
            total += count;
        }
        success(context, total);
    }

    static void error(SqlExecutionContext context, String sql, int batchSize, SQLException failure) {
        // Binding may have failed partway through. Log the template, not reconstructed parameters.
        try {
            if (LOGGER.isErrorEnabled()) {
                LOGGER.error("Executing mapper={}.{} sql={} batchSize={}",
                        mapper(context), id(context), limit(sql, MAX_CHARS), batchSize, failure);
            }
        } catch (RuntimeException diagnostic) {
            failure.addSuppressed(diagnostic);
        }
    }

    String preview() {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < captured && out.length() < MAX_CHARS; i++) {
            if (i > 0) {
                out.append("; ");
            }
            appendSql(out, sample[i]);
        }
        if (batchSize > captured) {
            out.append("; ... (+").append(batchSize - captured).append(" rows)");
        }
        return limit(out.toString(), MAX_CHARS);
    }

    private void appendSql(StringBuilder out, Object[] row) {
        int index = 0;
        boolean quoted = false;
        for (int i = 0; i < sql.length(); i++) {
            if (out.length() >= MAX_CHARS) {
                out.append("...");
                break;
            }
            char ch = sql.charAt(i);
            if (ch == '\'') {
                quoted = !quoted;
            }
            if (ch == '?' && !quoted && index < row.length) {
                appendValue(out, row[index++]);
            } else {
                out.append(ch);
            }
        }
    }

    private static void appendValue(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value.getClass().isArray()) {
            out.append('<').append(value.getClass().getComponentType().getSimpleName())
                    .append('[').append(Array.getLength(value)).append("]>");
        } else {
            String text = limit(String.valueOf(value), 256);
            if (value instanceof Number || value instanceof Boolean) {
                out.append(text);
            } else {
                out.append('\'').append(text.replace("'", "''")).append('\'');
            }
        }
    }

    private static String limit(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max - 3) + "...";
    }

    private static String mapper(SqlExecutionContext context) {
        return context == null || context.getMapperClassName() == null ? "-" : context.getMapperClassName();
    }

    private static String id(SqlExecutionContext context) {
        return context == null || context.getStatementId() == null ? "-" : context.getStatementId();
    }
}

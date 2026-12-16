package org.byteora.kyra.orm.runtime.dialect.impl;

import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.SqlRequest;
import org.byteora.kyra.orm.runtime.dialect.CountQueryRewriter;
import org.byteora.kyra.orm.runtime.dialect.QueryModel;
import org.byteora.kyra.orm.runtime.dialect.RenderContext;
import org.byteora.kyra.orm.runtime.dialect.SqlDialect;
import org.byteora.kyra.orm.runtime.internal.SqlText;

import java.util.Arrays;
import java.util.function.ToIntFunction;

public final class DefaultCountQueryRewriter implements CountQueryRewriter {
    @Override
    public SqlRequest rewrite(QueryModel queryModel, RenderContext context) {
        SqlRequest query = context.dialect().queryRenderer().render(queryModel, context);
        return rewrite(query.sql(), query.args(), context.dialect(), false, null);
    }

    @Override
    public SqlRequest rewriteRaw(String sql, Object[] args, RenderContext context) {
        return rewriteRaw(sql, args, context, null);
    }

    @Override
    public SqlRequest rewriteRaw(String sql, Object[] args, RenderContext context,
                                 ToIntFunction<String> projectionWidth) {
        // Raw callers historically did not need a render context.
        return rewrite(sql == null ? "" : sql.strip(), args == null ? new Object[0] : args,
                context == null ? null : context.dialect(), true, projectionWidth);
    }

    private static SqlRequest rewrite(String sql, Object[] args, SqlDialect dialect, boolean allowDirect,
                                      ToIntFunction<String> projectionWidth) {
        DbType db = dialect == null ? null : dialect.dbType();
        CountSqlScanner scan = new CountSqlScanner(sql, db);
        String alias = db == DbType.ORACLE ? "kyra_count" : "_count";
        if (dialect != null) {
            alias = dialect.identifiers().quote(alias);
        }
        if (!scan.scan(args.length)) {
            // Unknown syntax or ambiguous '?' operators: never guess which arguments to drop.
            return new SqlRequest("select count(*) from (" + SqlText.terminateLineComment(sql) + ") " + alias, args);
        }
        var order = scan.order();
        var tail = scan.tail();
        if (allowDirect && scan.direct()) {
            var from = scan.from();
            var cut = order == null ? tail : order;
            String count = "select count(*) " + scan.fromClause(cut);
            if (from.argsBefore() != 0 || cut.argsBefore() != args.length) {
                args = Arrays.copyOfRange(args, from.argsBefore(), cut.argsBefore());
            }
            return new SqlRequest(count, args);
        }

        // A wrapped count has the same unpaged semantics as a direct count. Keep WITH outside
        // the derived table and retain only arguments before the removed outer clauses.
        String prefix = sql.substring(0, scan.select());
        var cut = scan.stripOrder() ? order : tail;
        String body = sql.substring(scan.select(), cut.previousEnd());
        if (cut.argsBefore() != args.length) {
            args = Arrays.copyOf(args, cut.argsBefore());
        }
        // H2 rejects duplicate derived column names. Rename only at the table boundary so
        // GROUP BY, HAVING and retained ORDER BY expressions can still use the original aliases.
        int columns = scan.projectionColumns();
        if (db == DbType.H2 && columns == 0 && projectionWidth != null) {
            // '*' may stand for multiple columns. Prepare only the unpaged SELECT (including WITH).
            columns = projectionWidth.applyAsInt(sql.substring(0, cut.previousEnd()));
        }
        if (db == DbType.H2 && columns > 1) {
            var names = new StringBuilder(alias).append("(c1");
            for (int i = 2; i <= columns; i++) {
                names.append(",c").append(i);
            }
            alias = names.append(')').toString();
        }
        return new SqlRequest(prefix + "select count(*) from (" + body + ") " + alias, args);
    }
}

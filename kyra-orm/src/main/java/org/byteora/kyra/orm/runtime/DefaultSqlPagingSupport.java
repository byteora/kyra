package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.orm.query.Page;
import org.byteora.kyra.orm.query.Paging;
import org.byteora.kyra.orm.runtime.dialect.PageClause;
import org.byteora.kyra.orm.runtime.dialect.RenderContext;
import org.byteora.kyra.orm.runtime.dialect.impl.DefaultCountQueryRewriter;
import org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor;

import java.lang.reflect.Type;
import java.util.List;

public class DefaultSqlPagingSupport implements SqlPagingSupport {
    @Override
    public <T> Page<T> page(SqlExecutor sqlExecutor, SqlExecutionContext context, String sql, Object[] args, Paging paging, Class<T> elementType) {
        return page(sqlExecutor, context, sql, args, paging, (Type) elementType);
    }

    @Override
    public <T> Page<T> page(SqlExecutor sqlExecutor, SqlExecutionContext context, String sql, Object[] args,
                            Paging paging, Type elementType) {
        int current = paging == null || paging.getCurrent() == null || paging.getCurrent() < 1 ? 1 : paging.getCurrent();
        int size = paging == null || paging.getSize() == null || paging.getSize() < 1 ? 10 : paging.getSize();
        SqlExecutionContext select = context == null ? SqlExecutionContext.select(sqlExecutor) : context;
        SqlRequest finalRequest = sqlExecutor.intercept(select, new SqlRequest(sql, args));
        // Validate the final SQL before COUNT, including empty queries and interceptor-added limits.
        long offset = (current - 1L) * size;
        SqlRequest pageRequest = buildPageRequest(sqlExecutor, finalRequest.sql(), finalRequest.args(), size, offset);
        // A custom count rewriter may rearrange its array; page bindings must remain untouched.
        long total = executeCount(sqlExecutor, finalRequest.sql(), finalRequest.args());
        if (offset >= total) {
            return new Page<>(current, size, total, List.of());
        }
        List<T> records = sqlExecutor.selectList(
                pageRequest.sql(),
                pageRequest.args(),
                select.withoutInterceptors(),
                elementType
        );
        return new Page<>(current, size, total, records);
    }

    @Override
    public <T> Page<T> slice(SqlExecutor sqlExecutor, SqlExecutionContext context, String sql, Object[] args,
                             Paging paging, Type elementType) {
        int current = paging == null || paging.getCurrent() == null || paging.getCurrent() < 1 ? 1 : paging.getCurrent();
        int size = paging == null || paging.getSize() == null || paging.getSize() < 1 ? 10 : paging.getSize();
        SqlExecutionContext select = context == null ? SqlExecutionContext.select(sqlExecutor) : context;
        SqlRequest finalRequest = sqlExecutor.intercept(select, new SqlRequest(sql, args));
        long offset = (current - 1L) * size;
        SqlRequest pageRequest = buildPageRequest(sqlExecutor, finalRequest.sql(), finalRequest.args(), size, offset);
        List<T> records = sqlExecutor.selectList(
                pageRequest.sql(), pageRequest.args(), select.withoutInterceptors(), elementType);
        return new Page<>(current, size, null, records);
    }

    @Override
    public long count(SqlExecutor sqlExecutor, SqlExecutionContext context, String sql, Object[] args) {
        SqlExecutionContext select = context == null ? SqlExecutionContext.select(sqlExecutor) : context;
        SqlRequest finalRequest = sqlExecutor.intercept(select, new SqlRequest(sql, args));
        return executeCount(sqlExecutor, finalRequest.sql(), finalRequest.args());
    }

    long executeCountRequest(SqlExecutor sqlExecutor, SqlRequest countRequest) {
        List<Long> totals = sqlExecutor.executeQuery(
                countRequest.sql(),
                countRequest.args(),
                resultSet -> resultSet.getLong(1)
        );
        return totals.isEmpty() ? 0L : totals.getFirst();
    }

    long executeCount(SqlExecutor sqlExecutor, String sql, Object[] args) {
        return executeCountRequest(sqlExecutor, buildCountRequest(sqlExecutor, sql, args));
    }

    SqlRequest buildPageRequest(SqlExecutor sqlExecutor, String sql, Object[] args, long size, long offset) {
        var dialect = sqlExecutor.getSqlGenerator().dialect(sqlExecutor.getDbType());
        Number binding = offset;
        if (offset <= Integer.MAX_VALUE && offset >= Integer.MIN_VALUE) {
            binding = (int) offset;
        }
        return DefaultSqlGenerator.appendPaging(sql, args, dialect, new PageClause(binding, Math.toIntExact(size), false));
    }

    SqlRequest buildCountRequest(SqlExecutor sqlExecutor, String sql, Object[] args) {
        var dialect = sqlExecutor.getSqlGenerator().dialect(sqlExecutor.getDbType());
        var rewriter = dialect.countQueryRewriter();
        var context = new RenderContext(dialect);
        if (dialect.dbType() == DbType.H2 && rewriter instanceof DefaultCountQueryRewriter builtin
                && sqlExecutor instanceof DefaultSqlExecutor jdbc) {
            return builtin.rewriteRaw(sql, args, context, jdbc::projectionWidth);
        }
        return rewriter.rewriteRaw(sql, args, context);
    }
}

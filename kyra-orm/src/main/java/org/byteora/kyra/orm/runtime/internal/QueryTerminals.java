package org.byteora.kyra.orm.runtime.internal;

import org.byteora.kyra.orm.query.Column;
import org.byteora.kyra.orm.query.Expressions;
import org.byteora.kyra.orm.query.NamedSqlExpression;
import org.byteora.kyra.orm.query.Page;
import org.byteora.kyra.orm.query.Paging;
import org.byteora.kyra.orm.query.QueryDefinition;
import org.byteora.kyra.orm.query.WhereDefinition;
import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.SqlExecutionContext;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.SqlRequest;

import java.lang.reflect.Type;
import java.util.List;
import java.util.function.Function;

/** Shared terminal operations; callers keep their own rendering and mapper identity. */
public final class QueryTerminals {
    private QueryTerminals() {}

    public static long count(SqlExecutionContext.Builder builder, QueryDefinition query,
                             Function<QueryDefinition, SqlRequest> render) {
        var unpaged = query.withoutPaging();
        var request = render.apply(unpaged);
        var context = builder.countQuery(unpaged).build();
        var executor = context.getSqlExecutor();
        return executor.getSqlPagingSupport().count(executor, context, request.sql(), request.args());
    }

    public static <T> Page<T> page(SqlExecutionContext.Builder builder, QueryDefinition query,
                                   Function<QueryDefinition, SqlRequest> render, Paging paging, Type resultType) {
        if (query.hasPaging()) {
            throw new SqlExecutorException("page(...) cannot be combined with limit(...); remove the explicit limit/offset");
        }
        var request = render.apply(query);
        var context = builder.paging(paging).countQuery(query).build();
        var executor = context.getSqlExecutor();
        return executor.getSqlPagingSupport().page(executor, context, request.sql(), request.args(), paging, resultType);
    }

    /** A bounded page that does not run the count query. */
    public static <T> Page<T> slice(SqlExecutionContext.Builder builder, QueryDefinition query,
                                    Function<QueryDefinition, SqlRequest> render, Paging paging, Type resultType) {
        if (query.hasPaging()) {
            throw new SqlExecutorException("slice(...) cannot be combined with limit(...); remove the explicit limit/offset");
        }
        var request = render.apply(query);
        var context = builder.paging(paging).build();
        var executor = context.getSqlExecutor();
        return executor.getSqlPagingSupport().slice(executor, context, request.sql(), request.args(), paging, resultType);
    }

    public static boolean exists(SqlExecutionContext context, QueryDefinition query) {
        var where = query.where();
        if (where.limit() != null && where.limit() == 0) {
            return false;
        }
        var executor = context.getSqlExecutor();
        var db = executor.getDbType();
        boolean simple = canReplaceProjection(query);
        // Dropping an aggregate can change cardinality, and GROUP BY/HAVING may refer
        // to projected aliases. Keep the full projection inside EXISTS in those cases.
        var probe = new QueryDefinition(
                simple ? List.of(Expressions.raw("1")) : query.selectExpressions(),
                !simple && query.selectAll(), query.from(), query.joins(), query.groupByExpressions(),
                query.having(), new WhereDefinition(where.condition(), List.of(),
                        simple || where.offset() != null ? 1 : null, where.offset()));
        var request = executor.getSqlGenerator().renderQuery(probe, db);
        if (simple) {
            return !executor.selectList(request.sql(), request.args(), context, Integer.class).isEmpty();
        }
        // Interceptors must see the source tables, not a synthetic outer SELECT.
        var inner = executor.intercept(context, request);
        String select = db == DbType.ORACLE ? "SELECT 1 FROM DUAL" : "SELECT 1";
        return !executor.selectList(select + " WHERE EXISTS (" + inner.sql() + ")",
                inner.args(), context.withoutInterceptors(), Integer.class).isEmpty();
    }

    private static boolean canReplaceProjection(QueryDefinition query) {
        if (!query.groupByExpressions().isEmpty() || query.having() != null) {
            return false;
        }
        for (var expression : query.selectExpressions()) {
            var source = expression instanceof NamedSqlExpression named ? named.source() : expression;
            if (!(source instanceof Column<?, ?>)) {
                return false;
            }
        }
        return true;
    }
}

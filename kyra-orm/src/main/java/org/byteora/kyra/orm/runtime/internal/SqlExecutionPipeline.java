package org.byteora.kyra.orm.runtime.internal;

import org.byteora.kyra.orm.runtime.SqlExecutionContext;
import org.byteora.kyra.orm.runtime.SqlExecutor;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.SqlInterceptor;
import org.byteora.kyra.orm.runtime.SqlRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Prepares logical requests before JDBC statement creation or grouping into adjacent runs. */
public final class SqlExecutionPipeline {
    private final SqlExecutor executor;
    private final List<SqlInterceptor> interceptors = new CopyOnWriteArrayList<>();

    public SqlExecutionPipeline(SqlExecutor executor) {
        this.executor = executor;
    }

    /** Legacy mutable API; each invocation iterates a stable snapshot. */
    public List<SqlInterceptor> interceptors() {
        return interceptors;
    }

    public SqlRequest intercept(SqlExecutionContext context, SqlRequest request) {
        if (interceptors.isEmpty() || context != null && !context.isInterceptorEnabled()) return request;
        var effective = context == null ? SqlExecutionContext.update(executor) : context.withSqlExecutor(executor);
        var nested = effective.withoutInterceptors();
        for (var interceptor : interceptors) {
            request = interceptor.intercept(nested, request);
            if (request == null) {
                throw new SqlExecutorException("SqlInterceptor returned null request: " + interceptor.getClass().getName());
            }
        }
        return request;
    }

    public List<OrderedBatch> prepare(String sql, List<Object[]> rows, SqlExecutionContext context) {
        if (interceptors.isEmpty() || context != null && !context.isInterceptorEnabled()) {
            return List.of(OrderedBatch.checked(sql, rows));
        }
        var runs = new ArrayList<OrderedBatch>();
        for (var args : rows) {
            OrderedBatch.append(runs, executor.intercept(context, new SqlRequest(sql, args)));
        }
        return runs;
    }

    public List<OrderedBatch> prepare(List<SqlRequest> requests, SqlExecutionContext context) {
        var runs = new ArrayList<OrderedBatch>();
        for (var request : requests) OrderedBatch.append(runs, executor.intercept(context, request));
        return runs;
    }
}

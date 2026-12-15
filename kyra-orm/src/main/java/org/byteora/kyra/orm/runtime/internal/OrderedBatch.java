package org.byteora.kyra.orm.runtime.internal;

import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.SqlRequest;

import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/** A run of adjacent statements with the same SQL, never a global grouping. */
public record OrderedBatch(String sql, List<Object[]> args) {
    /** The no-interceptor path can validate a run without copying the caller's arrays. */
    public static OrderedBatch checked(String sql, List<Object[]> args) {
        int expected = parameterCount(args.getFirst());
        for (Object[] row : args) {
            checkCount(sql, expected, row);
        }
        return new OrderedBatch(sql, args);
    }

    private static int parameterCount(Object[] values) {
        return values == null ? 0 : values.length;
    }

    private static void checkCount(String sql, int expected, Object[] values) {
        if (expected != parameterCount(values)) {
            throw new SqlExecutorException("Inconsistent parameter count for batch: " + sql);
        }
    }

    public static void append(List<OrderedBatch> batches, SqlRequest request) {
        Object[] values = request.args();
        if (batches.isEmpty() || !batches.getLast().sql.equals(request.sql())) {
            batches.add(new OrderedBatch(request.sql(), new ArrayList<>()));
        }
        var current = batches.getLast().args;
        if (!current.isEmpty()) {
            checkCount(request.sql(), current.getFirst().length, values);
        }
        current.add(values);
    }

    public static int affectedRows(int[] counts) {
        int total = 0;
        for (int count : counts) {
            if (count == Statement.SUCCESS_NO_INFO) {
                total++;
            } else if (count < 0) {
                throw new SqlExecutorException("Batch statement failed with JDBC status " + count);
            } else {
                total += count;
            }
        }
        return total;
    }
}

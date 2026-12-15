package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.orm.runtime.SqlExecutionContext;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.internal.OrderedBatch;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

/** Adjacent statements that share SQL, executed on one borrowed connection. */
final class JdbcBatches {
    private JdbcBatches() {
    }

    @FunctionalInterface
    interface Binder {
        void bind(PreparedStatement statement, Object[] args, JdbcSqlLog log) throws SQLException;
    }

    static int[] execute(Connection connection, List<OrderedBatch> batches, int size,
                          SqlExecutionContext context, Binder binder) {
        OrderedBatch current = batches.getFirst();
        try {
            int[] results = batches.size() == 1 ? null : new int[size];
            int offset = 0;
            for (OrderedBatch batch : batches) {
                current = batch;
                try (PreparedStatement statement = connection.prepareStatement(batch.sql())) {
                    var log = JdbcSqlLog.start(batch.sql(), batch.args().size());
                    for (Object[] args : batch.args()) {
                        binder.bind(statement, args, log);
                        statement.addBatch();
                    }
                    int[] rows = statement.executeBatch();
                    log.batchSuccess(context, rows);
                    if (results == null) {
                        return rows;
                    }
                    System.arraycopy(rows, 0, results, offset, rows.length);
                    offset += rows.length;
                }
            }
            return results;
        } catch (SQLException ex) {
            JdbcSqlLog.error(context, current.sql(), current.args().size(), ex);
            throw new SqlExecutorException("Failed to execute batch: " + current.sql(), ex);
        }
    }
}

package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.orm.runtime.SqlExecutorException;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.function.Supplier;

/** One JDBC connection lease per thread, including the local transaction scope. */
final class JdbcSession {
    private final ThreadLocal<Lease> transaction = new ThreadLocal<>();

    <T> T inTransaction(Opener opener, Supplier<T> work) {
        Objects.requireNonNull(work, "work");
        if (transaction.get() != null) {
            throw new IllegalStateException("Nested JDBC transactions are not supported");
        }
        try (var connection = opener.open()) {
            if (!connection.getAutoCommit()) {
                throw new IllegalStateException("Local transactions require an auto-commit connection");
            }
            connection.setAutoCommit(false);
            transaction.set(new Lease(connection, false));
            T result;
            try {
                result = work.get();
                connection.commit();
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    connection.rollback();
                    // Never enable auto-commit if rollback failed: it could commit pending work.
                    connection.setAutoCommit(true);
                } catch (SQLException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            } finally {
                transaction.remove();
            }
            connection.setAutoCommit(true);
            return result;
        } catch (SQLException ex) {
            throw new SqlExecutorException("JDBC transaction failed", ex);
        }
    }

    Lease acquire(Opener opener) throws SQLException {
        var active = transaction.get();
        return active != null ? active : new Lease(opener.open(), true);
    }

    @FunctionalInterface
    interface Opener {
        Connection open() throws SQLException;
    }

    record Lease(Connection connection, boolean owned) implements AutoCloseable {
        @Override
        public void close() throws SQLException {
            if (owned) {
                connection.close();
            }
        }
    }
}

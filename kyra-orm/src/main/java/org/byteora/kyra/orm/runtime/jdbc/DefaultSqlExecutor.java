package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.DefaultSqlGenerator;
import org.byteora.kyra.orm.runtime.DefaultSqlPagingSupport;
import org.byteora.kyra.orm.runtime.IdGenerator;
import org.byteora.kyra.orm.runtime.RowHandler;
import org.byteora.kyra.orm.runtime.RowMapper;
import org.byteora.kyra.orm.runtime.SqlExecutionContext;
import org.byteora.kyra.orm.runtime.SqlGenerator;
import org.byteora.kyra.orm.runtime.SqlInterceptor;
import org.byteora.kyra.orm.runtime.SqlPagingSupport;
import org.byteora.kyra.orm.runtime.SqlRequest;
import org.byteora.kyra.orm.runtime.SqlExecutor;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.TypeConverter;
import org.byteora.kyra.orm.runtime.internal.OrderedBatch;

import javax.sql.DataSource;
import java.lang.reflect.Type;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

public class DefaultSqlExecutor implements SqlExecutor {
    private final DataSource dataSource;
    private final JdbcSession session = new JdbcSession();
    private TypeConverter typeConverter;
    private SqlPagingSupport sqlPagingSupport;
    private SqlGenerator sqlGenerator;
    private DbType dbType;
    private IdGenerator idGenerator;
    private final List<SqlInterceptor> interceptors;
    private volatile boolean allowsUnqualifiedWrites;
    private volatile int writeBatchSize = 512;

    public DefaultSqlExecutor(DataSource dataSource) {
        this.dataSource = dataSource;
        this.typeConverter = new TypeConverter();
        this.sqlPagingSupport = new DefaultSqlPagingSupport();
        this.sqlGenerator = new DefaultSqlGenerator();
        this.interceptors = new ArrayList<>();
    }

    public void setSqlPagingSupport(SqlPagingSupport sqlPagingSupport) {
        this.sqlPagingSupport = sqlPagingSupport;
    }

    public void setSqlGenerator(SqlGenerator sqlGenerator) {
        this.sqlGenerator = sqlGenerator;
    }

    public void setDbType(DbType dbType) {
        this.dbType = dbType;
    }

    public void setAllowsUnqualifiedWrites(boolean allowsUnqualifiedWrites) {
        this.allowsUnqualifiedWrites = allowsUnqualifiedWrites;
    }

    @Override
    public boolean allowsUnqualifiedWrites() {
        return allowsUnqualifiedWrites;
    }

    public void setWriteBatchSize(int writeBatchSize) {
        if (writeBatchSize < 1) {
            throw new IllegalArgumentException("writeBatchSize must be positive");
        }
        this.writeBatchSize = writeBatchSize;
    }

    @Override
    public int writeBatchSize() {
        return writeBatchSize;
    }

    public List<SqlInterceptor> getInterceptors() {
        return interceptors;
    }

    public void addInterceptor(SqlInterceptor... interceptors) {
        this.interceptors.addAll(Arrays.asList(interceptors));
    }

    public void addInterceptor(Collection<SqlInterceptor> interceptors) {
        this.interceptors.addAll(interceptors);
    }

    public DataSource getDataSource() {
        return dataSource;
    }

    /**
     * Runs synchronous work on this executor in one local JDBC transaction.
     * An exception escaping the callback rolls back all statements, including
     * completed batch chunks. Nested and framework-managed scopes are unsupported.
     */
    public <T> T inTransaction(Supplier<T> work) {
        return session.inTransaction(this::openConnection, work);
    }

    @Override
    public <T> T selectOne(String sql, Object[] args, Class<T> resultType) {
        return selectOne(sql, args, (Type) resultType);
    }

    @Override
    public <T> T selectOne(String sql, Object[] args, Type resultType) {
        return selectOne(sql, args, SqlExecutionContext.select(this), resultType);
    }

    @Override
    public <T> T selectOne(String sql, Object[] args, SqlExecutionContext context, Class<T> resultType) {
        return selectOne(sql, args, context, (Type) resultType);
    }

    @Override
    public <T> T selectOne(String sql, Object[] args, SqlExecutionContext context, Type resultType) {
        SqlRequest request = intercept(context, new SqlRequest(sql, args));
        RowMapper<T> mapper = createRowMapper(resultType);
        return query(request.sql(), request.argsView(), context, 0, rs -> {
            if (!rs.next()) {
                return new QueryResult<>(null, 0);
            }
            T value = mapper.mapRow(rs);
            if (rs.next()) {
                throw new SqlExecutorException("Expected one row but got more than one for sql: " + request.sql());
            }
            return new QueryResult<>(value, 1);
        });
    }

    @Override
    public <T> List<T> selectList(String sql, Object[] args, Class<T> resultType) {
        return selectList(sql, args, (Type) resultType);
    }

    @Override
    public <T> List<T> selectList(String sql, Object[] args, Type elementType) {
        return selectList(sql, args, SqlExecutionContext.select(this), elementType);
    }

    @Override
    public <T> List<T> selectList(String sql, Object[] args, SqlExecutionContext context, Class<T> resultType) {
        return selectList(sql, args, context, (Type) resultType);
    }

    @Override
    public <T> List<T> selectList(String sql, Object[] args, SqlExecutionContext context, Type elementType) {
        SqlRequest request = intercept(context, new SqlRequest(sql, args));
        return executeQuery(request.sql(), request.argsView(), context, createRowMapper(elementType));
    }

    @Override
    public <T, E extends Exception> void forEach(String sql, Object[] args, SqlExecutionContext context,
                                                 Type elementType, int fetchSize, RowHandler<? super T, E> handler) throws E {
        Objects.requireNonNull(handler, "handler");
        if (fetchSize < 0) {
            throw new IllegalArgumentException("fetchSize must not be negative");
        }
        SqlRequest request = intercept(context, new SqlRequest(sql, args));
        RowMapper<T> mapper = createRowMapper(elementType);
        this.<Void, E>query(request.sql(), request.argsView(), context, fetchSize, rs -> {
            long rows = 0;
            while (rs.next()) {
                T row = mapper.mapRow(rs);
                try {
                    handler.accept(row);
                } catch (Exception failure) {
                    if (failure instanceof SQLException sqlFailure) {
                        throw new HandlerSqlFailure(sqlFailure);
                    }
                    throw failure;
                }
                rows++;
            }
            return new QueryResult<>(null, rows);
        });
    }

    @Override
    public TypeConverter getTypeConverter() {
        return typeConverter;
    }

    @Override
    public void setTypeConverter(TypeConverter typeConverter) {
        this.typeConverter = typeConverter;
    }

    @Override
    public IdGenerator getIdGenerator() {
        return idGenerator;
    }

    @Override
    public void setIdGenerator(IdGenerator idGenerator) {
        this.idGenerator = idGenerator;
    }

    @Override
    public SqlPagingSupport getSqlPagingSupport() {
        return sqlPagingSupport;
    }

    @Override
    public DbType getDbType() {
        if (dbType != null) {
            return dbType;
        }
        try (var lease = acquireConnection()) {
            dbType = DbTypes.infer(lease.connection());
            return dbType;
        } catch (SQLException ex) {
            throw new SqlExecutorException("Failed to open connection for DbType inference", ex);
        }
    }

    @Override
    public SqlGenerator getSqlGenerator() {
        return sqlGenerator;
    }

    @Override
    public int update(String sql, Object[] args) {
        return update(sql, args, SqlExecutionContext.update(this));
    }

    @Override
    public int update(String sql, Object[] args, SqlExecutionContext context) {
        SqlRequest request = intercept(context, new SqlRequest(sql, args));
        Object[] requestArgs = request.argsView();
        try (var lease = acquireConnection()) {
            try (PreparedStatement statement = lease.connection().prepareStatement(request.sql())) {
                var log = JdbcSqlLog.start(request.sql(), 0);
                bindParameters(statement, requestArgs, log);
                int updated = statement.executeUpdate();
                log.success(context, updated);
                return updated;
            }
        } catch (SQLException ex) {
            JdbcSqlLog.error(context, request.sql(), 0, ex);
            throw new SqlExecutorException("Failed to execute update: " + request.sql(), ex);
        }
    }

    @Override
    public <T> T updateAndReturnGeneratedKey(String sql, Object[] args, Class<T> resultType) {
        return updateAndReturnGeneratedKey(sql, args, SqlExecutionContext.update(this), resultType);
    }

    public <T> T updateAndReturnGeneratedKey(String sql, Object[] args, SqlExecutionContext context, Class<T> resultType) {
        SqlRequest request = intercept(context, new SqlRequest(sql, args));
        Object[] requestArgs = request.argsView();
        try (var lease = acquireConnection()) {
            try (PreparedStatement statement = lease.connection().prepareStatement(request.sql(), Statement.RETURN_GENERATED_KEYS)) {
                var log = JdbcSqlLog.start(request.sql(), 0);
                bindParameters(statement, requestArgs, log);
                int updated = statement.executeUpdate();
                log.success(context, updated);
                if (updated < 1) {
                    return null;
                }
                try (ResultSet generatedKeys = statement.getGeneratedKeys()) {
                    if (generatedKeys.next()) {
                        return typeConverter.cast(generatedKeys, 1, resultType);
                    }
                }
            }
            return null;
        } catch (SQLException ex) {
            JdbcSqlLog.error(context, request.sql(), 0, ex);
            throw new SqlExecutorException("Failed to execute update with generated key: " + request.sql(), ex);
        }
    }

    @Override
    public int[] executeBatch(String sql, List<Object[]> batchArgs) {
        return executeBatch(sql, batchArgs, SqlExecutionContext.update(this));
    }

    @Override
    public int[] executeBatch(String sql, List<Object[]> batchArgs, SqlExecutionContext context) {
        if (batchArgs == null || batchArgs.isEmpty()) {
            return new int[0];
        }
        if (interceptors.isEmpty() || (context != null && !context.isInterceptorEnabled())) {
            return executeBatches(List.of(OrderedBatch.checked(sql, batchArgs)), batchArgs.size(), context);
        }
        var batches = new ArrayList<OrderedBatch>();
        for (Object[] args : batchArgs) {
            OrderedBatch.append(batches, intercept(context, new SqlRequest(sql, args)));
        }
        return executeBatches(batches, batchArgs.size(), context);
    }

    @Override
    public int executeOrderedBatch(List<SqlRequest> requests) {
        return executeOrderedBatch(requests, SqlExecutionContext.update(this));
    }

    @Override
    public int executeOrderedBatch(List<SqlRequest> requests, SqlExecutionContext context) {
        if (requests.isEmpty()) {
            return 0;
        }
        var batches = new ArrayList<OrderedBatch>();
        for (SqlRequest request : requests) {
            OrderedBatch.append(batches, intercept(context, request));
        }
        return OrderedBatch.affectedRows(executeBatches(batches, requests.size(), context));
    }

    private int[] executeBatches(List<OrderedBatch> batches, int size, SqlExecutionContext context) {
        try (var lease = acquireConnection()) {
            return JdbcBatches.execute(lease.connection(), batches, size, context, this::bindParameters);
        } catch (SQLException ex) {
            throw new SqlExecutorException("Failed to execute batch", ex);
        }
    }

    @Override
    public <T> List<T> executeQuery(String sql, Object[] args, RowMapper<T> rowMapper) {
        return executeQuery(sql, args, null, rowMapper);
    }

    /** Resolve wildcard projections without executing the query or fetching any rows. */
    public int projectionWidth(String sql) {
        try (var lease = acquireConnection();
             PreparedStatement statement = lease.connection().prepareStatement(sql)) {
            ResultSetMetaData metadata = statement.getMetaData();
            return metadata == null ? 0 : metadata.getColumnCount();
        } catch (SQLException ex) {
            throw new SqlExecutorException("Failed to resolve query projection width: " + sql, ex);
        }
    }

    private <T> List<T> executeQuery(String sql, Object[] args, SqlExecutionContext context, RowMapper<T> rowMapper) {
        return query(sql, args, context, 0, rs -> {
            var results = new ArrayList<T>();
            while (rs.next()) {
                results.add(rowMapper.mapRow(rs));
            }
            return new QueryResult<>(results, results.size());
        });
    }

    private record QueryResult<R>(R value, long rows) {}

    /** Keep a handler's SQLException out of the JDBC failure path until resources are closed. */
    private static final class HandlerSqlFailure extends RuntimeException {
        HandlerSqlFailure(SQLException cause) {
            super(null, cause, true, false);
        }
    }

    @FunctionalInterface
    private interface ResultReader<R, E extends Exception> {
        QueryResult<R> read(ResultSet resultSet) throws SQLException, E;
    }

    private <R, E extends Exception> R query(String sql, Object[] args, SqlExecutionContext context,
                                             int fetchSize, ResultReader<R, E> reader) throws E {
        try (var lease = acquireConnection();
             PreparedStatement statement = lease.connection().prepareStatement(sql)) {
            if (fetchSize > 0) {
                statement.setFetchSize(fetchSize);
            }
            var log = JdbcSqlLog.start(sql, 0);
            bindParameters(statement, args, log);
            try (ResultSet resultSet = statement.executeQuery()) {
                QueryResult<R> result = reader.read(resultSet);
                log.success(context, result.rows());
                return result.value();
            }
        } catch (HandlerSqlFailure ex) {
            // Only exceptions thrown by RowHandler<T, E> can reach this branch.
            @SuppressWarnings("unchecked")
            E failure = (E) ex.getCause();
            for (Throwable cleanup : ex.getSuppressed()) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        } catch (SQLException ex) {
            JdbcSqlLog.error(context, sql, 0, ex);
            throw new SqlExecutorException("Failed to execute query: " + sql, ex);
        }
    }

    protected Connection openConnection() throws SQLException {
        return dataSource.getConnection();
    }

    private JdbcSession.Lease acquireConnection() throws SQLException {
        return session.acquire(this::openConnection);
    }

    private <T> RowMapper<T> createRowMapper(Type elementType) {
        return RowMappers.create(elementType, typeConverter);
    }

    @Override
    public SqlRequest intercept(SqlExecutionContext context, SqlRequest originalRequest) {
        if (interceptors.isEmpty()) {
            return originalRequest;
        }
        SqlExecutionContext effectiveContext = context == null ? SqlExecutionContext.update(this) : context.withSqlExecutor(this);
        if (!effectiveContext.isInterceptorEnabled()) {
            return originalRequest;
        }
        SqlExecutionContext interceptorContext = effectiveContext.withoutInterceptors();
        SqlRequest current = originalRequest;
        for (SqlInterceptor interceptor : interceptors) {
            SqlRequest intercepted = interceptor.intercept(interceptorContext, current);
            if (intercepted == null) {
                throw new SqlExecutorException("SqlInterceptor returned null request: " + interceptor.getClass().getName());
            }
            current = intercepted;
        }
        return current;
    }

    private void bindParameters(PreparedStatement statement, Object[] args, JdbcSqlLog log) throws SQLException {
        int length = args == null ? 0 : args.length;
        Object[] sample = log.nextRow(length);
        for (int i = 0; i < length; i++) {
            Object value = typeConverter.fieldToColumn(args[i]);
            statement.setObject(i + 1, value);
            if (sample != null && i < sample.length) {
                sample[i] = value;
            }
        }
    }

}

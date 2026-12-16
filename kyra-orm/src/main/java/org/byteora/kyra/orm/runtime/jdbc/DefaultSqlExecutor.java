package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.SqlConfiguration;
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
import org.byteora.kyra.orm.runtime.internal.SqlExecutionPipeline;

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
import java.util.function.IntFunction;
import java.util.function.Supplier;

public class DefaultSqlExecutor implements SqlExecutor {
    private final DataSource dataSource;
    private final JdbcSession session = new JdbcSession();
    private final SqlExecutionPipeline pipeline = new SqlExecutionPipeline(this);
    private volatile SqlConfiguration configuration;
    private volatile DbType inferredDbType;

    public DefaultSqlExecutor(DataSource dataSource) {
        this(dataSource, SqlConfiguration.defaults());
    }

    public DefaultSqlExecutor(DataSource dataSource, SqlConfiguration configuration) {
        this.dataSource = dataSource;
        this.configuration = Objects.requireNonNull(configuration, "configuration");
    }

    public SqlConfiguration configuration() {
        return configuration;
    }

    public synchronized void setSqlPagingSupport(SqlPagingSupport sqlPagingSupport) {
        configuration = configuration.withPagingSupport(sqlPagingSupport);
    }

    public synchronized void setSqlGenerator(SqlGenerator sqlGenerator) {
        configuration = configuration.withSqlGenerator(sqlGenerator);
    }

    public synchronized void setDbType(DbType dbType) {
        inferredDbType = null;
        configuration = configuration.withDbType(dbType);
    }

    public synchronized void setAllowsUnqualifiedWrites(boolean allowsUnqualifiedWrites) {
        configuration = configuration.withAllowsUnqualifiedWrites(allowsUnqualifiedWrites);
    }

    @Override
    public boolean allowsUnqualifiedWrites() {
        return configuration.allowsUnqualifiedWrites();
    }

    public synchronized void setWriteBatchSize(int writeBatchSize) {
        configuration = configuration.withWriteBatchSize(writeBatchSize);
    }

    @Override
    public int writeBatchSize() {
        return configuration.writeBatchSize();
    }

    public List<SqlInterceptor> getInterceptors() {
        return pipeline.interceptors();
    }

    public void addInterceptor(SqlInterceptor... interceptors) {
        pipeline.interceptors().addAll(Arrays.asList(interceptors));
    }

    public void addInterceptor(Collection<SqlInterceptor> interceptors) {
        pipeline.interceptors().addAll(interceptors);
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
        return query(request, context, 0, rs -> {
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
        return executeQuery(request, context, createRowMapper(elementType));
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
        this.<Void, E>query(request, context, fetchSize, rs -> {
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
        return configuration.typeConverter();
    }

    @Override
    public synchronized void setTypeConverter(TypeConverter typeConverter) {
        configuration = configuration.withTypeConverter(typeConverter);
    }

    @Override
    public IdGenerator getIdGenerator() {
        return configuration.idGenerator();
    }

    @Override
    public synchronized void setIdGenerator(IdGenerator idGenerator) {
        configuration = configuration.withIdGenerator(idGenerator);
    }

    @Override
    public SqlPagingSupport getSqlPagingSupport() {
        return configuration.pagingSupport();
    }

    @Override
    public DbType getDbType() {
        DbType configured = configuration.dbType();
        if (configured != null) return configured;
        DbType cached = inferredDbType;
        if (cached != null) return cached;
        try (var lease = acquireConnection()) {
            return inferredDbType = DbTypes.infer(lease.connection());
        } catch (SQLException ex) {
            throw new SqlExecutorException("Failed to open connection for DbType inference", ex);
        }
    }

    @Override
    public SqlGenerator getSqlGenerator() {
        return configuration.sqlGenerator();
    }

    @Override
    public int update(String sql, Object[] args) {
        return update(sql, args, SqlExecutionContext.update(this));
    }

    @Override
    public int update(String sql, Object[] args, SqlExecutionContext context) {
        SqlRequest request = intercept(context, new SqlRequest(sql, args));
        try (var lease = acquireConnection()) {
            try (PreparedStatement statement = lease.connection().prepareStatement(request.sql())) {
                var log = JdbcSqlLog.start(request.sql(), 0);
                bindParameters(statement, request.argCount(), request::arg, log);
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

    @Override
    public <T> T updateAndReturnGeneratedKey(String sql, Object[] args, SqlExecutionContext context, Class<T> resultType) {
        SqlRequest request = intercept(context, new SqlRequest(sql, args));
        try (var lease = acquireConnection()) {
            try (PreparedStatement statement = lease.connection().prepareStatement(request.sql(), Statement.RETURN_GENERATED_KEYS)) {
                var log = JdbcSqlLog.start(request.sql(), 0);
                bindParameters(statement, request.argCount(), request::arg, log);
                int updated = statement.executeUpdate();
                log.success(context, updated);
                if (updated < 1) {
                    return null;
                }
                try (ResultSet generatedKeys = statement.getGeneratedKeys()) {
                    if (generatedKeys.next()) {
                        return getTypeConverter().cast(generatedKeys, 1, resultType);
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
        return executeBatches(pipeline.prepare(sql, batchArgs, context), batchArgs.size(), context);
    }

    @Override
    public int executeOrderedBatch(List<SqlRequest> requests) {
        return executeOrderedBatch(requests, SqlExecutionContext.update(this));
    }

    @Override
    public int executeOrderedBatch(List<SqlRequest> requests, SqlExecutionContext context) {
        if (requests == null || requests.isEmpty()) {
            return 0;
        }
        var batches = pipeline.prepare(requests, context);
        return OrderedBatch.affectedRows(executeBatches(batches, requests.size(), context));
    }

    private int[] executeBatches(List<OrderedBatch> batches, int size, SqlExecutionContext context) {
        try (var lease = acquireConnection()) {
            return JdbcBatches.execute(lease.connection(), batches, size, context, (statement, args, log) ->
                    bindParameters(statement, args == null ? 0 : args.length, i -> args[i], log));
        } catch (SQLException ex) {
            throw new SqlExecutorException("Failed to execute batch", ex);
        }
    }

    @Override
    public <T> List<T> executeQuery(String sql, Object[] args, RowMapper<T> rowMapper) {
        return executeQuery(new SqlRequest(sql, args), null, rowMapper);
    }

    /** Resolve wildcard projections without executing the query or fetching any rows. */
    @Override
    public int projectionWidth(String sql) {
        try (var lease = acquireConnection();
             PreparedStatement statement = lease.connection().prepareStatement(sql)) {
            ResultSetMetaData metadata = statement.getMetaData();
            return metadata == null ? 0 : metadata.getColumnCount();
        } catch (SQLException ex) {
            throw new SqlExecutorException("Failed to resolve query projection width: " + sql, ex);
        }
    }

    private <T> List<T> executeQuery(SqlRequest request, SqlExecutionContext context, RowMapper<T> rowMapper) {
        return query(request, context, 0, rs -> {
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

    private <R, E extends Exception> R query(SqlRequest request, SqlExecutionContext context,
                                             int fetchSize, ResultReader<R, E> reader) throws E {
        String sql = request.sql();
        try (var lease = acquireConnection();
             PreparedStatement statement = lease.connection().prepareStatement(sql)) {
            if (fetchSize > 0) {
                statement.setFetchSize(fetchSize);
            }
            var log = JdbcSqlLog.start(sql, 0);
            bindParameters(statement, request.argCount(), request::arg, log);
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
        return RowMappers.create(elementType, getTypeConverter());
    }

    @Override
    public SqlRequest intercept(SqlExecutionContext context, SqlRequest originalRequest) {
        return pipeline.intercept(context, originalRequest);
    }

    private void bindParameters(PreparedStatement statement, int length, IntFunction<Object> args,
                                JdbcSqlLog log) throws SQLException {
        var typeConverter = getTypeConverter();
        Object[] sample = log.nextRow(length);
        for (int i = 0; i < length; i++) {
            Object value = typeConverter.fieldToColumn(args.apply(i));
            statement.setObject(i + 1, value);
            if (sample != null && i < sample.length) {
                sample[i] = value;
            }
        }
    }

}

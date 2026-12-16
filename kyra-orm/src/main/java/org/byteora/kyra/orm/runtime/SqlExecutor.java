package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.core.runtime.RuntimeTypes;
import org.byteora.kyra.orm.runtime.internal.OrderedBatch;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

public interface SqlExecutor {
    <T> T selectOne(String sql, Object[] args, Class<T> resultType);

    /**
     * Generic result entry point. Existing executors that only implement the Class API fall back to
     * the raw type; implementations that support generic row mapping should override this method.
     */
    @SuppressWarnings("unchecked")
    default <T> T selectOne(String sql, Object[] args, Type resultType) {
        return selectOne(sql, args, (Class<T>) RuntimeTypes.rawClass(resultType));
    }

    <T> List<T> selectList(String sql, Object[] args, Class<T> resultType);

    @SuppressWarnings("unchecked")
    default <T> List<T> selectList(String sql, Object[] args, Type elementType) {
        return selectList(sql, args, (Class<T>) RuntimeTypes.rawClass(elementType));
    }

    int update(String sql, Object[] args);

    <T> T updateAndReturnGeneratedKey(String sql, Object[] args, Class<T> resultType);

    int[] executeBatch(String sql, List<Object[]> batchArgs);

    /**
     * Executes a bounded chunk in input order. A successful JDBC statement with
     * unknown row count counts as one. Legacy executors receive adjacent runs.
     */
    default int executeOrderedBatch(List<SqlRequest> requests) {
        return executeOrderedBatch(requests, SqlExecutionContext.update(this));
    }

    /** Preserves the caller's command type and mapper identity for interceptors. */
    default int executeOrderedBatch(List<SqlRequest> requests, SqlExecutionContext context) {
        if (requests == null || requests.isEmpty()) {
            return 0;
        }
        var batches = new ArrayList<OrderedBatch>();
        for (SqlRequest request : requests) {
            OrderedBatch.append(batches, request);
        }
        int total = 0;
        for (OrderedBatch batch : batches) {
            total += OrderedBatch.affectedRows(executeBatch(batch.sql(), batch.args(), context));
        }
        return total;
    }

    default <T> T updateAndReturnGeneratedKey(String sql, Object[] args, SqlExecutionContext context, Class<T> resultType) {
        return updateAndReturnGeneratedKey(sql, args, resultType);
    }

    /** Unqualified mapper updates and deletes are rejected unless this returns true. */
    default boolean allowsUnqualifiedWrites() {
        return false;
    }

    /** Maximum statements per ordered batch. Values below one are treated as one. */
    default int writeBatchSize() {
        return 512;
    }

    TypeConverter getTypeConverter();

    void setTypeConverter(TypeConverter typeConverter);

    IdGenerator getIdGenerator();

    void setIdGenerator(IdGenerator idGenerator);

    <T> T selectOne(String sql, Object[] args, SqlExecutionContext context, Class<T> resultType);

    @SuppressWarnings("unchecked")
    default <T> T selectOne(String sql, Object[] args, SqlExecutionContext context, Type resultType) {
        return selectOne(sql, args, context, (Class<T>) RuntimeTypes.rawClass(resultType));
    }

    <T> List<T> selectList(String sql, Object[] args, SqlExecutionContext context, Class<T> resultType);

    @SuppressWarnings("unchecked")
    default <T> List<T> selectList(String sql, Object[] args, SqlExecutionContext context, Type elementType) {
        return selectList(sql, args, context, (Class<T>) RuntimeTypes.rawClass(elementType));
    }

    /**
     * Visits rows in query order. Zero uses the driver's default fetch size.
     * Implementations must stop when the handler throws and release query resources.
     */
    <T, E extends Exception> void forEach(String sql, Object[] args, SqlExecutionContext context,
                                         Type elementType, int fetchSize, RowHandler<? super T, E> handler) throws E;

    int update(String sql, Object[] args, SqlExecutionContext context);

    int[] executeBatch(String sql, List<Object[]> batchArgs, SqlExecutionContext context);

    SqlPagingSupport getSqlPagingSupport();

    DbType getDbType();

    SqlGenerator getSqlGenerator();

    /** Optional metadata capability for wildcard projections. Zero means unknown. */
    default int projectionWidth(String sql) {
        return 0;
    }

    /**
     * Applies configured interceptors and returns the final SQL request.
     *
     * <p>Paging support uses this hook before deriving count and page SQL so both queries are based
     * on interceptor-modified SQL. Executors without interceptor support may keep the default
     * identity implementation.</p>
     */
    default SqlRequest intercept(SqlExecutionContext context, SqlRequest request) {
        return request;
    }

    <T> List<T> executeQuery(String sql, Object[] args, RowMapper<T> rowMapper);
}

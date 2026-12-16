package org.byteora.kyra.orm.mapper;

import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.Page;
import org.byteora.kyra.orm.query.Paging;
import org.byteora.kyra.orm.query.QueryDefinition;
import org.byteora.kyra.orm.query.Tables;
import org.byteora.kyra.orm.query.UpdateWrapper;
import org.byteora.kyra.orm.query.WhereWrapper;
import org.byteora.kyra.orm.query.WhereDefinition;
import org.byteora.kyra.orm.query.Conditions;
import org.byteora.kyra.orm.runtime.AbstractMapper;
import org.byteora.kyra.core.runtime.Reflector;
import org.byteora.kyra.core.runtime.ReflectorRegistry;
import org.byteora.kyra.core.runtime.internal.ReflectorPlan;
import org.byteora.kyra.orm.runtime.DefaultIdGenerator;
import org.byteora.kyra.orm.runtime.SqlExecutionContext;
import org.byteora.kyra.orm.runtime.SqlExecutor;
import org.byteora.kyra.orm.runtime.SqlRequest;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.internal.QueryTerminals;
import org.byteora.kyra.orm.xml.SqlCommandType;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

public class BaseMapperImpl<T> extends AbstractMapper<T> implements BaseMapper<T> {
    protected final Table<T> table;
    private volatile WritePlan<T> cachedPlan;

    public BaseMapperImpl(SqlExecutor sqlExecutor, Class<T> type) {
        this(sqlExecutor, Tables.get(type));
    }

    public BaseMapperImpl(SqlExecutor sqlExecutor, Table<T> table) {
        super(sqlExecutor, table.type());
        this.table = table;
    }

    @Override
    public T selectById(Serializable id) {
        QueryDefinition queryDefinition = new QueryDefinition(
                List.of(),
                true,
                table,
                List.of(),
                List.of(),
                null,
                new WhereDefinition(Conditions.eq(table.idColumn(), id), List.of(), null, null)
        );
        SqlRequest request = sqlExecutor.getSqlGenerator().renderQuery(queryDefinition, sqlExecutor.getDbType());
        return sqlExecutor.selectOne(request.sql(), request.args(), selectContext("selectById"), type);
    }

    @Override
    public List<T> selectByIds(Collection<? extends Serializable> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        QueryDefinition queryDefinition = new QueryDefinition(
                List.of(),
                true,
                table,
                List.of(),
                List.of(),
                null,
                new WhereDefinition(Conditions.in(table.idColumn(), ids), List.of(), null, null)
        );
        SqlRequest request = sqlExecutor.getSqlGenerator().renderQuery(queryDefinition, sqlExecutor.getDbType());
        return sqlExecutor.selectList(request.sql(), request.args(), selectContext("selectByIds"), type);
    }

    @Override
    public List<T> list(WhereWrapper query) {
        query = normalize(query);
        SqlRequest request = sqlExecutor.getSqlGenerator().renderSelect(table, query.toDefinition(), sqlExecutor.getDbType());
        return sqlExecutor.selectList(request.sql(), request.args(), selectContext("list"), type);
    }

    @Override
    public T one(WhereWrapper query) {
        query = normalize(query);
        SqlRequest request = sqlExecutor.getSqlGenerator().renderSelect(table, query.toDefinition(), sqlExecutor.getDbType());
        return sqlExecutor.selectOne(request.sql(), request.args(), selectContext("one"), type);
    }

    @Override
    public long count(WhereWrapper query) {
        return QueryTerminals.count(selectContextBuilder("count"), selectDefinition(query), this::renderSelect);
    }

    @Override
    public boolean exists(WhereWrapper query) {
        return QueryTerminals.exists(selectContext("exists"), selectDefinition(query));
    }

    @Override
    public Page<T> page(Paging paging, WhereWrapper query) {
        return QueryTerminals.page(selectContextBuilder("page"), selectDefinition(query), this::renderSelect, paging, type);
    }

    @Override
    public int insert(T entity) {
        var plan = writePlan();
        InsertSpec spec = buildInsertSpec(entity, plan);
        SqlRequest request = spec.request();
        if (spec.assignGeneratedId()) {
            Object generatedKey = sqlExecutor.updateAndReturnGeneratedKey(
                    request.sql(), request.args(), writeContext(SqlCommandType.INSERT, "insert"), table.idColumn().javaType());
            plan.reflector().set(entity, plan.idFieldIndex(), generatedKey);
            return generatedKey == null ? 0 : 1;
        }
        return write(SqlCommandType.INSERT, "insert", request);
    }

    @Override
    public int insert(Collection<T> entities) {
        if (entities == null || entities.isEmpty()) return 0;
        var plan = writePlan();
        return executeBatch(entities, SqlCommandType.INSERT, "insert", entity -> buildInsertSpec(entity, plan).request());
    }

    @Override
    public int updateById(T entity) {
        SqlRequest request = buildUpdateByIdRequest(entity, writePlan());
        return request == null ? 0 : write(SqlCommandType.UPDATE, "updateById", request);
    }

    @Override
    public int updateById(Collection<T> entities) {
        if (entities == null || entities.isEmpty()) return 0;
        var plan = writePlan();
        return executeBatch(entities, SqlCommandType.UPDATE, "updateById", entity -> buildUpdateByIdRequest(entity, plan));
    }

    private int executeBatch(Collection<T> entities, SqlCommandType command, String method, Function<T, SqlRequest> render) {
        int batchSize = Math.max(1, sqlExecutor.writeBatchSize());
        var requests = new ArrayList<SqlRequest>(Math.min(batchSize, entities.size()));
        var context = writeContext(command, method);
        int total = 0;
        for (T entity : entities) {
            SqlRequest request = render.apply(entity);
            if (request == null) {
                continue;
            }
            requests.add(request);
            if (requests.size() == batchSize) {
                total += sqlExecutor.executeOrderedBatch(requests, context);
                requests.clear();
            }
        }
        return requests.isEmpty() ? total : total + sqlExecutor.executeOrderedBatch(requests, context);
    }

    @Override
    public int delete(WhereWrapper query) {
        query = normalize(query);
        WhereDefinition definition = query.toDefinition();
        requireCondition(definition, "delete");
        return write(SqlCommandType.DELETE, "delete", renderDelete(definition));
    }

    @Override
    public int deleteAll() {
        return write(SqlCommandType.DELETE, "deleteAll",
                renderDelete(new WhereDefinition(null, List.of(), null, null)));
    }

    @Override
    public int update(UpdateWrapper updateWrapper) {
        var definition = updateWrapper.toDefinition();
        requireCondition(definition.where(), "update");
        return write(SqlCommandType.UPDATE, "update", renderUpdate(definition));
    }

    @Override
    public int updateAll(UpdateWrapper updateWrapper) {
        return write(SqlCommandType.UPDATE, "updateAll", renderUpdate(updateWrapper.toDefinition()));
    }

    @Override
    public int deleteById(Serializable id) {
        return write(SqlCommandType.DELETE, "deleteById", renderDelete(
                new WhereDefinition(Conditions.eq(table.idColumn(), id), List.of(), null, null)));
    }

    @Override
    public int deleteByIds(Collection<? extends Serializable> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        return write(SqlCommandType.DELETE, "deleteByIds", renderDelete(
                new WhereDefinition(Conditions.in(table.idColumn(), ids), List.of(), null, null)));
    }

    private void requireCondition(WhereDefinition where, String operation) {
        if ((where != null && !where.isUnrestricted()) || sqlExecutor.allowsUnqualifiedWrites()) {
            return;
        }
        throw new SqlExecutorException(operation + " requires a condition; use "
                + ("delete".equals(operation) ? "deleteAll()" : "updateAll(...)") + " to affect every row");
    }

    private int write(SqlCommandType command, String method, SqlRequest request) {
        return sqlExecutor.update(request.sql(), request.args(), writeContext(command, method));
    }

    private SqlExecutionContext writeContext(SqlCommandType command, String method) {
        return SqlExecutionContext.builder(command).sqlExecutor(sqlExecutor).mapper(getClass(), method).build();
    }

    private SqlRequest renderDelete(WhereDefinition where) {
        return sqlExecutor.getSqlGenerator().renderDelete(table, where, sqlExecutor.getDbType());
    }

    private SqlRequest renderUpdate(org.byteora.kyra.orm.query.UpdateDefinition definition) {
        return sqlExecutor.getSqlGenerator().renderUpdate(table, definition, sqlExecutor.getDbType());
    }

    private record WritePlan<T>(Reflector<T> reflector, int idFieldIndex, List<String> columns) {}

    private WritePlan<T> writePlan() {
        Reflector<T> current = ReflectorRegistry.get(type);
        var plan = cachedPlan;
        if (plan != null && plan.reflector() == current) return plan;
        if (current == null) throw new SqlExecutorException("Missing reflector for " + type.getName());
        int id = current.fieldIndex(idFieldName());
        if (id < 0) throw new SqlExecutorException("Missing id field for " + type.getName());
        var metadata = ReflectorPlan.resolve(type, current);
        var columns = new ArrayList<String>(metadata.size());
        for (int i = 0; i < metadata.size(); i++) {
            columns.add(i == id ? table.idColumn().columnName() : table.columnName(metadata.name(i)));
        }
        plan = new WritePlan<>(current, id, List.copyOf(columns));
        cachedPlan = plan;
        return plan;
    }

    private WhereWrapper normalize(WhereWrapper query) {
        return query == null ? new WhereWrapper() : query;
    }

    private QueryDefinition selectDefinition(WhereWrapper query) {
        return new QueryDefinition(List.of(), true, table, List.of(), List.of(), null, normalize(query).toDefinition());
    }

    private SqlRequest renderSelect(QueryDefinition definition) {
        return sqlExecutor.getSqlGenerator().renderSelect(table, definition.where(), sqlExecutor.getDbType());
    }

    private SqlExecutionContext selectContext(String methodName) {
        return selectContextBuilder(methodName).build();
    }

    private SqlExecutionContext.Builder selectContextBuilder(String methodName) {
        return SqlExecutionContext.builder(SqlCommandType.SELECT)
                .sqlExecutor(sqlExecutor)
                .mapper(getClass(), methodName);
    }

    private String idFieldName() {
        return table.fieldName(table.idColumn().columnName());
    }

    private InsertSpec buildInsertSpec(T entity, WritePlan<T> plan) {
        List<String> columns = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        boolean assignGeneratedId = appendInsertId(entity, plan.reflector(), plan.idFieldIndex(), columns, args);
        appendNonIdFields(entity, plan, columns, args);
        if (columns.isEmpty()) {
            throw new SqlExecutorException("Insert requires at least one non-null field: " + type.getName());
        }
        SqlRequest request = sqlExecutor.getSqlGenerator().renderInsert(table, columns, args, sqlExecutor.getDbType());
        return new InsertSpec(request, assignGeneratedId);
    }

    private boolean appendInsertId(T entity, Reflector<T> reflector, int idFieldIndex, List<String> columns, List<Object> args) {
        if (table.idStrategy() == org.byteora.kyra.orm.annotation.IdStrategy.NONE) {
            Object idValue = reflector.get(entity, idFieldIndex);
            if (idValue != null) {
                columns.add(table.idColumn().columnName());
                args.add(idValue);
                return false;
            }
            return true;
        }
        Object idValue = reflector.get(entity, idFieldIndex);
        if (idValue == null) {
            idValue = generateId(entity);
        }
        if (idValue != null) {
            reflector.set(entity, idFieldIndex, idValue);
            columns.add(table.idColumn().columnName());
            args.add(idValue);
        }
        return false;
    }

    private Object generateId(T entity) {
        return DefaultIdGenerator.INSTANCE.generate(sqlExecutor, table, entity);
    }

    private SqlRequest buildUpdateByIdRequest(T entity, WritePlan<T> plan) {
        Object idValue = plan.reflector().get(entity, plan.idFieldIndex());
        if (idValue == null) {
            throw new SqlExecutorException("Update by id requires non-null id field: " + type.getName());
        }
        List<String> columns = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        appendNonIdFields(entity, plan, columns, args);
        if (columns.isEmpty()) {
            return null;
        }
        return sqlExecutor.getSqlGenerator().renderUpdateById(table, columns, args, idValue, sqlExecutor.getDbType());
    }

    private void appendNonIdFields(T entity, WritePlan<T> plan,
                                   List<String> columns, List<Object> args) {
        for (int fieldIndex = 0; fieldIndex < plan.columns().size(); fieldIndex++) {
            if (fieldIndex == plan.idFieldIndex()) {
                continue;
            }
            Object value = plan.reflector().get(entity, fieldIndex);
            if (value == null) {
                continue;
            }
            columns.add(plan.columns().get(fieldIndex));
            args.add(value);
        }
    }

    private record InsertSpec(SqlRequest request, boolean assignGeneratedId) {
    }
}

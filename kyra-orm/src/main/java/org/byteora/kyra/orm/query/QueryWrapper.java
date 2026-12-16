package org.byteora.kyra.orm.query;

import org.byteora.kyra.orm.runtime.RowHandler;
import org.byteora.kyra.orm.runtime.SqlExecutionContext;
import org.byteora.kyra.orm.runtime.SqlExecutor;
import org.byteora.kyra.orm.runtime.SqlRequest;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.internal.QueryTerminals;
import org.byteora.kyra.orm.xml.SqlCommandType;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

public final class QueryWrapper<R> {
    private final List<SqlExpression> selectExpressions = new ArrayList<>();
    private final List<QueryJoin> joins = new ArrayList<>();
    private final List<SqlExpression> groupByExpressions = new ArrayList<>();
    private final WhereWrapper whereWrapper = new WhereWrapper();
    private final SqlExecutor sqlExecutor;
    private final Type resultType;
    private Condition having;
    private Table<?> from;
    private boolean explicitSelect;
    private boolean selectAll;
    private int fetchSize;

    QueryWrapper(SqlExecutor sqlExecutor, Type resultType) {
        this.sqlExecutor = Objects.requireNonNull(sqlExecutor, "sqlExecutor");
        this.resultType = Objects.requireNonNull(resultType, "resultType");
    }

    public QueryWrapper<R> select(SqlExpression... expressions) {
        if (selectAll) {
            throw new SqlExecutorException("select(...) and selectAll() are mutually exclusive");
        }
        explicitSelect = true;
        Collections.addAll(selectExpressions, expressions);
        return this;
    }

    public QueryWrapper<R> selectAll() {
        if (explicitSelect) {
            throw new SqlExecutorException("selectAll() and select(...) are mutually exclusive");
        }
        this.selectAll = true;
        return this;
    }

    public QueryWrapper<R> from(Table<?> table) {
        this.from = Objects.requireNonNull(table, "table");
        return this;
    }

    public JoinStep<R> leftJoin(Table<?> table) {
        return new JoinStep<>(this, "LEFT JOIN", table);
    }

    public QueryWrapper<R> leftJoin(Table<?> table, Condition on) {
        return leftJoin(table).on(on);
    }

    public QueryWrapper<R> leftJoin(Table<?> table, Consumer<PredicateBuilder> on) {
        return leftJoin(table).on(on);
    }

    public JoinStep<R> innerJoin(Table<?> table) {
        return new JoinStep<>(this, "INNER JOIN", table);
    }

    public QueryWrapper<R> innerJoin(Table<?> table, Condition on) {
        return innerJoin(table).on(on);
    }

    public QueryWrapper<R> innerJoin(Table<?> table, Consumer<PredicateBuilder> on) {
        return innerJoin(table).on(on);
    }

    public JoinStep<R> rightJoin(Table<?> table) {
        return new JoinStep<>(this, "RIGHT JOIN", table);
    }

    public QueryWrapper<R> rightJoin(Table<?> table, Condition on) {
        return rightJoin(table).on(on);
    }

    public QueryWrapper<R> rightJoin(Table<?> table, Consumer<PredicateBuilder> on) {
        return rightJoin(table).on(on);
    }

    public QueryWrapper<R> where(Consumer<PredicateBuilder> consumer) {
        whereWrapper.where(consumer);
        return this;
    }

    public QueryWrapper<R> where(Condition condition) {
        whereWrapper.condition(condition);
        return this;
    }

    public QueryWrapper<R> where(Condition... conditions) {
        whereWrapper.where(conditions);
        return this;
    }

    public QueryWrapper<R> groupBy(SqlExpression... expressions) {
        groupByExpressions.clear();
        for (SqlExpression expression : expressions) {
            groupByExpressions.add(Expressions.reference(expression));
        }
        return this;
    }

    public QueryWrapper<R> groupBy(NamedSqlExpression... expressions) {
        return groupBy((SqlExpression[]) expressions);
    }

    public QueryWrapper<R> groupByAlias(String... aliases) {
        groupByExpressions.clear();
        for (String alias : aliases) {
            groupByExpressions.add(Expressions.aliasRef(alias));
        }
        return this;
    }

    public QueryWrapper<R> having(Consumer<PredicateBuilder> consumer) {
        PredicateBuilder builder = new PredicateBuilder();
        consumer.accept(builder);
        this.having = builder.build();
        return this;
    }

    public QueryWrapper<R> having(Condition condition) {
        this.having = condition;
        return this;
    }

    public QueryWrapper<R> having(Condition... conditions) {
        this.having = Conditions.and(conditions);
        return this;
    }

    public QueryWrapper<R> orderBy(Consumer<OrderBuilder> consumer) {
        whereWrapper.orderBy(consumer);
        return this;
    }

    public QueryWrapper<R> orderBy(Order... orders) {
        whereWrapper.orderBy(orders);
        return this;
    }

    public QueryWrapper<R> limit(int limit) {
        whereWrapper.limit(limit);
        return this;
    }

    public QueryWrapper<R> limit(int offset, int limit) {
        whereWrapper.limit(offset, limit);
        return this;
    }

    /** Sets a positive JDBC fetch hint for forEach; this is not a result limit. */
    public QueryWrapper<R> fetchSize(int size) {
        if (size <= 0) {
            throw new IllegalArgumentException("fetchSize must be positive");
        }
        this.fetchSize = size;
        return this;
    }

    public QueryDefinition toDefinition() {
        if (from == null) {
            throw new SqlExecutorException("QueryWrapper requires from(table) before rendering SQL");
        }
        return new QueryDefinition(
                selectExpressions,
                selectAll,
                from,
                joins,
                groupByExpressions,
                having,
                whereWrapper.toDefinition()
        );
    }

    public R one() {
        SqlRequest request = renderQuery(toDefinition());
        return sqlExecutor.selectOne(request.sql(), request.args(), context("one"), resultType);
    }

    public List<R> list() {
        SqlRequest request = renderQuery(toDefinition());
        return sqlExecutor.selectList(request.sql(), request.args(), context("list"), resultType);
    }

    /** Consumes rows synchronously, closing the JDBC resources even if the handler fails. */
    public <E extends Exception> void forEach(RowHandler<? super R, E> handler) throws E {
        SqlRequest request = renderQuery(toDefinition());
        sqlExecutor.forEach(request.sql(), request.args(), context("forEach"), resultType, fetchSize, handler);
    }

    /** Counts result rows (groups for grouped queries), ignoring the DSL's limit and offset. */
    public long count() {
        return QueryTerminals.count(contextBuilder("count"), toDefinition(), this::renderQuery);
    }

    public Page<R> page(int current, int size) {
        return page(Paging.of(current, size));
    }

    /** Applies one page to an unbounded query; cannot be combined with {@code limit(...)}. */
    public Page<R> page(Paging paging) {
        Objects.requireNonNull(paging, "paging");
        return QueryTerminals.page(contextBuilder("page"), toDefinition(), this::renderQuery, paging, resultType);
    }

    /** The same window as {@link #page(Paging)} without the count query. {@code total} is null. */
    public Page<R> slice(int current, int size) {
        return QueryTerminals.slice(contextBuilder("slice"), toDefinition(), this::renderQuery,
                Paging.of(current, size), resultType);
    }

    /**
     * Keyset page ordered by the entity id. A null cursor starts at the first id.
     * Replaces ordering and limit for this execution only. Requires one result per entity id.
     */
    public List<R> seek(Object afterExclusive, int size) {
        if (from == null) {
            throw new SqlExecutorException("seek(...) requires from(...)");
        }
        if (size < 1) {
            throw new IllegalArgumentException("size must be positive");
        }
        var query = toDefinition();
        if (!query.joins().isEmpty() || !query.groupByExpressions().isEmpty() || query.having() != null) {
            throw new SqlExecutorException("seek(...) requires a single ungrouped table; use slice(...) for joins or groups");
        }
        Column<?, ?> id = query.from().idColumn();
        Condition filter = query.where().condition();
        if (afterExclusive != null) {
            filter = Conditions.and(filter, id.gt(afterExclusive));
        }
        var window = new WhereDefinition(filter, List.of(id.asc()), size, null);
        SqlRequest request = renderQuery(query.withWhere(window));
        return sqlExecutor.selectList(request.sql(), request.args(), context("seek"), resultType);
    }

    public boolean exists() {
        return QueryTerminals.exists(context("exists"), toDefinition());
    }

    private SqlRequest renderQuery(QueryDefinition definition) {
        return sqlExecutor.getSqlGenerator().renderQuery(definition, sqlExecutor.getDbType());
    }

    private SqlExecutionContext context(String methodName) {
        return contextBuilder(methodName).build();
    }

    private SqlExecutionContext.Builder contextBuilder(String methodName) {
        return SqlExecutionContext.builder(SqlCommandType.SELECT)
                .sqlExecutor(sqlExecutor)
                .mapper(DSLContext.class, methodName);
    }

    private void addJoin(String joinType, Table<?> table, Condition on) {
        joins.add(new QueryJoin(joinType, table, on));
    }

    public static final class JoinStep<R> {
        private final QueryWrapper<R> owner;
        private final String joinType;
        private final Table<?> table;

        private JoinStep(QueryWrapper<R> owner, String joinType, Table<?> table) {
            this.owner = owner;
            this.joinType = joinType;
            this.table = table;
        }

        public QueryWrapper<R> on(Condition condition) {
            owner.addJoin(joinType, table, condition);
            return owner;
        }

        public QueryWrapper<R> on(Consumer<PredicateBuilder> consumer) {
            PredicateBuilder builder = new PredicateBuilder();
            consumer.accept(builder);
            return on(builder.build());
        }
    }

}

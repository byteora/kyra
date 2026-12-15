package org.byteora.kyra.orm.runtime;

import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.QueryDefinition;
import org.byteora.kyra.orm.query.UpdateDefinition;
import org.byteora.kyra.orm.query.WhereDefinition;
import org.byteora.kyra.orm.runtime.dialect.DefaultSqlDialectRegistry;
import org.byteora.kyra.orm.runtime.dialect.DeleteModel;
import org.byteora.kyra.orm.runtime.dialect.PageClause;
import org.byteora.kyra.orm.runtime.dialect.QueryModelMapper;
import org.byteora.kyra.orm.runtime.dialect.RenderContext;
import org.byteora.kyra.orm.runtime.dialect.SqlDialect;
import org.byteora.kyra.orm.runtime.dialect.SqlDialectRegistry;
import org.byteora.kyra.orm.runtime.dialect.UpdateModel;
import org.byteora.kyra.orm.runtime.dialect.impl.CountSqlScanner;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class DefaultSqlGenerator implements SqlGenerator {
    private final SqlDialectRegistry dialectRegistry;
    // Only built-in renderers guarantee positional values, with the ID last for updates.
    // No entity classes, table instances or bound values are retained.
    private record WriteShape(DbType dialect, String table, String alias, String updateId, List<String> columns) {}

    private final Map<WriteShape, String> templates;

    public DefaultSqlGenerator() {
        this(new DefaultSqlDialectRegistry());
    }

    public DefaultSqlGenerator(SqlDialectRegistry dialectRegistry) {
        this.dialectRegistry = dialectRegistry;
        this.templates = getClass() == DefaultSqlGenerator.class && dialectRegistry instanceof DefaultSqlDialectRegistry
                ? Collections.synchronizedMap(new LinkedHashMap<>(32, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<WriteShape, String> eldest) {
                        return size() > 512;
                    }
                }) : null;
    }

    @Override
    public SqlDialect dialect(DbType dbType) {
        return dialectRegistry.require(dbType);
    }

    @Override
    public SqlRequest renderQuery(QueryDefinition definition, DbType dbType) {
        SqlDialect dialect = dialect(dbType);
        return dialect.queryRenderer().render(QueryModelMapper.from(definition), new RenderContext(dialect));
    }

    @Override
    public SqlRequest rewriteCount(QueryDefinition definition, DbType dbType) {
        SqlDialect dialect = dialect(dbType);
        return dialect.countQueryRewriter().rewrite(QueryModelMapper.from(definition.withoutPaging()), new RenderContext(dialect));
    }

    @Override
    public SqlRequest renderSelect(Table<?> table, WhereDefinition whereDefinition, DbType dbType) {
        QueryDefinition definition = new QueryDefinition(
                java.util.List.of(),
                true,
                table,
                java.util.List.of(),
                java.util.List.of(),
                null,
                whereDefinition
        );
        return renderQuery(definition, dbType);
    }

    @Override
    public SqlRequest renderDelete(Table<?> table, WhereDefinition whereDefinition, DbType dbType) {
        SqlDialect dialect = dialect(dbType);
        return dialect.deleteRenderer().render(new DeleteModel(table, whereDefinition), new RenderContext(dialect));
    }

    @Override
    public SqlRequest renderUpdate(Table<?> table, UpdateDefinition updateDefinition, DbType dbType) {
        SqlDialect dialect = dialect(dbType);
        return dialect.updateRenderer().render(new UpdateModel(table, updateDefinition), new RenderContext(dialect));
    }

    @Override
    public SqlRequest renderUpdateById(Table<?> table, List<String> columns, List<Object> values,
                                       Object id, DbType dbType) {
        if (columns.isEmpty() || columns.size() != values.size()) {
            throw new IllegalArgumentException("Update by id requires one value per column and at least one column");
        }
        if (templates == null || table.idColumn().table() != table) {
            return SqlGenerator.super.renderUpdateById(table, columns, values, id, dbType);
        }
        var key = new WriteShape(dbType, table.tableName(), table.alias(), table.idColumn().columnName(), List.copyOf(columns));
        String sql = templates.get(key);
        if (sql == null) {
            SqlRequest request = SqlGenerator.super.renderUpdateById(table, columns, values, id, dbType);
            templates.put(key, request.sql());
            return request;
        }
        Object[] args = values.toArray(new Object[values.size() + 1]);
        args[values.size()] = id;
        return new SqlRequest(sql, args);
    }

    @Override
    public SqlRequest renderInsert(Table<?> table, List<String> columns, List<Object> args, DbType dbType) {
        if (columns.size() != args.size()) {
            throw new IllegalArgumentException("Insert requires one value per column");
        }
        if (templates == null) {
            return renderInsertRequest(table, columns, args, dbType);
        }
        var key = new WriteShape(dbType, table.tableName(), table.alias(), null, List.copyOf(columns));
        String sql = templates.get(key);
        if (sql != null) {
            return new SqlRequest(sql, args.toArray());
        }
        SqlRequest request = renderInsertRequest(table, columns, args, dbType);
        templates.put(key, request.sql());
        return request;
    }

    private SqlRequest renderInsertRequest(Table<?> table, List<String> columns, List<Object> args, DbType dbType) {
        SqlDialect dialect = dialect(dbType);
        return dialect.insertRenderer().render(
                new org.byteora.kyra.orm.runtime.dialect.InsertModel(table, columns, args),
                new RenderContext(dialect)
        );
    }

    public SqlRequest appendPaging(String sql, Object[] args, DbType dbType, boolean dataChange, Integer limit, Integer offset) {
        return appendPaging(sql, args, dialect(dbType), new PageClause(offset, limit, dataChange));
    }

    static SqlRequest appendPaging(String sql, Object[] args, SqlDialect dialect, PageClause page) {
        RenderContext context = new RenderContext(dialect);
        var source = page.forDataMutation() || page.limit() == null
                ? new CountSqlScanner.PageSource(sql, "", 0) : CountSqlScanner.splitPageSource(sql, dialect.dbType());
        context.sql().append(source.body());
        List<Object> bindings = args == null ? List.of() : Arrays.asList(args);
        int split = bindings.size() - source.lockArgs();
        if (split < 0) {
            throw new SqlExecutorException("Missing binding for the locking clause");
        }
        context.args().addAll(split == bindings.size() ? bindings : bindings.subList(0, split));
        dialect.paging().render(page, context);
        if (!source.lock().isEmpty()) {
            context.sql().append(' ').append(source.lock());
            context.args().addAll(bindings.subList(split, bindings.size()));
        }
        return context.toRequest();
    }
}

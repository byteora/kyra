package org.byteora.kyra.orm.runtime.dialect;

import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.SqlRequest;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public final class RenderContext {
    private final SqlDialect dialect;
    private final StringBuilder sql;
    private final List<Object> args;
    private final Map<Table<?>, String> columnQualifiers;

    public RenderContext(SqlDialect dialect) {
        this(dialect, new StringBuilder(), new ArrayList<>(), new IdentityHashMap<>());
    }

    public RenderContext(SqlDialect dialect, StringBuilder sql, List<Object> args) {
        this(dialect, sql, args, new IdentityHashMap<>());
    }

    public RenderContext(SqlDialect dialect, StringBuilder sql, List<Object> args, Map<Table<?>, String> columnQualifiers) {
        this.dialect = dialect;
        this.sql = sql;
        this.args = args;
        this.columnQualifiers = columnQualifiers;
    }

    public static RenderContext bridge(DbType dbType, StringBuilder sql, List<Object> args) {
        return new RenderContext(SqlDialects.dialect(dbType), sql, args);
    }

    public SqlDialect dialect() {
        return dialect;
    }

    public StringBuilder sql() {
        return sql;
    }

    public List<Object> args() {
        return args;
    }

    public String tableReference(Table<?> table) {
        return dialect.identifiers().tableReference(table.tableName(), table.alias());
    }

    public void clearColumnQualifiers() {
        columnQualifiers.clear();
    }

    public void qualify(Table<?> table, String qualifier) {
        if (qualifier == null || qualifier.isBlank()) {
            columnQualifiers.remove(table);
            return;
        }
        columnQualifiers.put(table, qualifier);
    }

    public String columnQualifier(Table<?> table) {
        return columnQualifiers.get(table);
    }

    public SqlRequest toRequest() {
        return new SqlRequest(sql.toString(), args.toArray());
    }
}

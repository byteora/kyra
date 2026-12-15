package org.byteora.kyra.orm.runtime.dialect.impl;

import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.WhereDefinition;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.SqlRequest;
import org.byteora.kyra.orm.runtime.dialect.PageClause;
import org.byteora.kyra.orm.runtime.dialect.RenderContext;

/** Shared single-table write clauses. Check the operation before PageClause erases its kind. */
enum Mutation {
    UPDATE, DELETE;

    void begin(Table<?> table, WhereDefinition where, RenderContext context) {
        var dialect = context.dialect();
        if (where != null && where.limit() != null) {
            var capabilities = dialect.capabilities();
            boolean supported = this == UPDATE ? capabilities.supportsUpdateLimit() : capabilities.supportsDeleteLimit();
            if (!supported) {
                throw new SqlExecutorException("Dialect " + dialect.id() + " does not support LIMIT on " + this);
            }
        }
        context.clearColumnQualifiers();
        context.qualify(table, table.alias());
        context.sql().append(this == UPDATE ? "update " : "delete from ").append(context.tableReference(table));
    }

    static SqlRequest finish(WhereDefinition where, RenderContext context) {
        if (where != null) {
            if (where.condition() != null) {
                context.sql().append(" WHERE ");
                where.condition().appendTo(context);
            }
            // Orders already know how to render themselves; no intermediate OrderItem list.
            for (int i = 0; i < where.orders().size(); i++) {
                context.sql().append(i == 0 ? " ORDER BY " : ", ");
                where.orders().get(i).appendTo(context);
            }
        }
        context.dialect().paging().render(new PageClause(
                where == null ? null : where.offset(), where == null ? null : where.limit(), true), context);
        return context.toRequest();
    }
}

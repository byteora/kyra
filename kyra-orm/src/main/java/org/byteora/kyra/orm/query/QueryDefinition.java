package org.byteora.kyra.orm.query;

import java.util.List;

public record QueryDefinition(
        List<SqlExpression> selectExpressions,
        boolean selectAll,
        Table<?> from,
        List<QueryJoin> joins,
        List<SqlExpression> groupByExpressions,
        Condition having,
        WhereDefinition where
) {
    public boolean hasPaging() {
        return where != null && (where.limit() != null || where.offset() != null);
    }

    /** Removes only the DSL's outer limit/offset, leaving the original query unchanged. */
    public QueryDefinition withoutPaging() {
        if (!hasPaging()) {
            return this;
        }
        return new QueryDefinition(selectExpressions, selectAll, from, joins, groupByExpressions, having,
                new WhereDefinition(where.condition(), where.orders(), null, null));
    }
}

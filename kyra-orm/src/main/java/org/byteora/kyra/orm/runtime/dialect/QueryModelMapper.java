package org.byteora.kyra.orm.runtime.dialect;

import org.byteora.kyra.orm.query.NamedSqlExpression;
import org.byteora.kyra.orm.query.Order;
import org.byteora.kyra.orm.query.QueryDefinition;
import org.byteora.kyra.orm.query.QueryJoin;
import org.byteora.kyra.orm.query.SqlExpression;

import java.util.List;
import java.util.function.Function;

public final class QueryModelMapper {
    private QueryModelMapper() {
    }

    public static QueryModel from(QueryDefinition definition) {
        var where = definition.where();
        return new QueryModel(
                definition,
                items(definition.selectExpressions(), QueryModelMapper::toSelectItem),
                items(definition.joins(), QueryModelMapper::toJoinItem),
                items(definition.groupByExpressions(), GroupByItem::new),
                where == null ? List.of() : items(where.orders(), QueryModelMapper::toOrderItem),
                new WhereClause(where == null ? null : where.condition()),
                new HavingClause(definition.having())
        );
    }

    private static <S, T> List<T> items(List<S> values, Function<S, T> mapper) {
        return switch (values.size()) {
            case 0 -> List.of();
            case 1 -> List.of(mapper.apply(values.getFirst()));
            default -> values.stream().map(mapper).toList();
        };
    }

    private static SelectItem toSelectItem(SqlExpression expression) {
        if (expression instanceof NamedSqlExpression namedSqlExpression) {
            return new SelectItem(namedSqlExpression.source(), namedSqlExpression.alias());
        }
        return new SelectItem(expression, null);
    }

    private static OrderItem toOrderItem(Order order) {
        return new OrderItem(order.expression(), order.ascending());
    }

    private static JoinItem toJoinItem(QueryJoin join) {
        return new JoinItem(join.joinType(), join.table(), join.on());
    }
}

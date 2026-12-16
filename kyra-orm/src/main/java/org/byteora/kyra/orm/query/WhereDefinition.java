package org.byteora.kyra.orm.query;

import java.util.List;

public record WhereDefinition(
        Condition condition,
        List<Order> orders,
        Integer limit,
        Integer offset
) {
    public WhereDefinition {
        orders = List.copyOf(orders);
    }

    public boolean isUnrestricted() {
        return condition == null || ConditionNodes.truth(condition) == ConditionNodes.Truth.TRUE;
    }
}

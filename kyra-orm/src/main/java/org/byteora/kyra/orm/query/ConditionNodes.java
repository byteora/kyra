package org.byteora.kyra.orm.query;

import org.byteora.kyra.orm.runtime.dialect.RenderContext;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

final class ConditionNodes {
    private ConditionNodes() {
    }

    record ValueCondition(SqlExpression left, String operator, Object value) implements ConditionNode {
        ValueCondition {
            left = Expressions.reference(left);
        }

        @Override
        public void appendTo(RenderContext context) {
            left.appendTo(context);
            context.sql().append(' ').append(operator).append(" ?");
            context.args().add(value);
        }
    }

    record ExpressionCondition(SqlExpression left, String operator, SqlExpression right) implements ConditionNode {
        ExpressionCondition {
            left = Expressions.reference(left);
            right = Expressions.reference(right);
        }

        @Override
        public void appendTo(RenderContext context) {
            left.appendTo(context);
            context.sql().append(' ').append(operator).append(' ');
            right.appendTo(context);
        }
    }

    record NullCondition(SqlExpression expression, boolean negated) implements ConditionNode {
        NullCondition {
            expression = Expressions.reference(expression);
        }

        @Override
        public void appendTo(RenderContext context) {
            expression.appendTo(context);
            context.sql().append(negated ? " IS NOT NULL" : " IS NULL");
        }
    }

    record InCondition(SqlExpression expression, String operator, Collection<?> items,
                       boolean whenEmptyAlwaysTrue) implements ConditionNode {
        InCondition {
            expression = Expressions.reference(expression);
        }

        @Override
        public void appendTo(RenderContext context) {
            if (items.isEmpty()) {
                context.sql().append(whenEmptyAlwaysTrue ? "1 = 1" : "1 = 0");
                return;
            }
            int chunk = 1_000;
            if (items.size() <= chunk) {
                appendGroup(context, items);
                return;
            }
            // Render the expression once. A value expression can carry its own bindings.
            int argStart = context.args().size();
            var sql = context.sql();
            int sqlStart = sql.length();
            expression.appendTo(context);
            String rendered = sql.substring(sqlStart);
            var expressionArgs = List.copyOf(context.args().subList(argStart, context.args().size()));
            sql.setLength(sqlStart);
            context.args().subList(argStart, context.args().size()).clear();
            String joiner = "NOT IN".equals(operator) ? " AND " : " OR ";
            sql.append('(');
            var iterator = items.iterator();
            boolean first = true;
            while (iterator.hasNext()) {
                if (!first) sql.append(joiner);
                first = false;
                sql.append(rendered).append(' ').append(operator).append(" (");
                context.args().addAll(expressionArgs);
                for (int count = 0; count < chunk && iterator.hasNext(); count++) {
                    if (count > 0) sql.append(", ");
                    sql.append('?');
                    context.args().add(iterator.next());
                }
                sql.append(')');
            }
            sql.append(')');
        }

        private void appendGroup(RenderContext context, Collection<?> values) {
            expression.appendTo(context);
            context.sql().append(' ').append(operator).append(" (")
                    .append(values.stream().map(e -> "?").collect(Collectors.joining(", ")));
            context.sql().append(')');
            context.args().addAll(values);
        }
    }

    record BetweenCondition(SqlExpression expression, Object start, Object end) implements ConditionNode {
        BetweenCondition {
            expression = Expressions.reference(expression);
        }

        @Override
        public void appendTo(RenderContext context) {
            expression.appendTo(context);
            context.sql().append(" BETWEEN ? AND ?");
            context.args().add(start);
            context.args().add(end);
        }
    }

    record GroupCondition(Condition condition) implements ConditionNode {
        @Override
        public void appendTo(RenderContext context) {
            context.sql().append('(');
            condition.appendTo(context);
            context.sql().append(')');
        }
    }

    record NotCondition(Condition condition) implements ConditionNode {
        @Override
        public void appendTo(RenderContext context) {
            context.sql().append("NOT (");
            condition.appendTo(context);
            context.sql().append(')');
        }
    }

    record CompositeCondition(String operator, List<Condition> conditions) implements ConditionNode {
        @Override
        public void appendTo(RenderContext context) {
            context.sql().append('(');
            for (int i = 0; i < conditions.size(); i++) {
                if (i > 0) {
                    context.sql().append(' ').append(operator).append(' ');
                }
                conditions.get(i).appendTo(context);
            }
            context.sql().append(')');
        }
    }

    private static List<Object> copy(Iterable<?> values) {
        List<Object> items = new ArrayList<>();
        for (Object value : values) {
            items.add(value);
        }
        return List.copyOf(items);
    }
}

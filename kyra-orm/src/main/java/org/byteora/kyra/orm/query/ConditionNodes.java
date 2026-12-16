package org.byteora.kyra.orm.query;

import org.byteora.kyra.orm.runtime.dialect.RenderContext;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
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
            // Keep null elements (SQL NULL) but freeze membership before validation and rendering.
            items = Collections.unmodifiableList(Arrays.asList(items.toArray()));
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
            var expressionArgs = context.args().subList(argStart, context.args().size()).toArray();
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
                Collections.addAll(context.args(), expressionArgs);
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

    record CompositeCondition(String operator, List<Condition> conditions, boolean grouped) implements ConditionNode {
        CompositeCondition(String operator, List<Condition> conditions) {
            this(operator, conditions, true);
        }

        CompositeCondition {
            conditions = List.copyOf(conditions);
        }

        @Override
        public void appendTo(RenderContext context) {
            if (grouped) context.sql().append('(');
            for (int i = 0; i < conditions.size(); i++) {
                if (i > 0) {
                    context.sql().append(' ').append(operator).append(' ');
                }
                Condition child = conditions.get(i);
                boolean wrap = "AND".equals(operator) && child instanceof CompositeCondition nested
                        && !nested.grouped() && "OR".equals(nested.operator());
                if (wrap) context.sql().append('(');
                child.appendTo(context);
                if (wrap) context.sql().append(')');
            }
            if (grouped) context.sql().append(')');
        }
    }

    enum Truth { TRUE, FALSE, UNKNOWN }

    /** Only fold constants produced by the DSL, never guess the meaning of custom SQL. */
    static Truth truth(Condition condition) {
        if (condition instanceof InCondition in && in.items().isEmpty()) {
            return in.whenEmptyAlwaysTrue() ? Truth.TRUE : Truth.FALSE;
        }
        if (condition instanceof GroupCondition group) return truth(group.condition());
        if (condition instanceof NotCondition not) {
            return switch (truth(not.condition())) {
                case TRUE -> Truth.FALSE;
                case FALSE -> Truth.TRUE;
                case UNKNOWN -> Truth.UNKNOWN;
            };
        }
        if (condition instanceof CompositeCondition composite) {
            boolean and = "AND".equals(composite.operator());
            Truth decisive = and ? Truth.FALSE : Truth.TRUE;
            Truth result = and ? Truth.TRUE : Truth.FALSE;
            for (Condition child : composite.conditions()) {
                Truth value = truth(child);
                if (value == decisive) return value;
                if (value == Truth.UNKNOWN) result = value;
            }
            return result;
        }
        return Truth.UNKNOWN;
    }
}

package org.byteora.kyra.orm.query;

import org.byteora.kyra.orm.runtime.dialect.RenderContext;

record AliasedExpression(SqlExpression expression, String alias) implements NamedSqlExpression {
    @Override
    public SqlExpression source() {
        return expression;
    }

    @Override
    public void appendTo(RenderContext context) {
        expression.appendTo(context);
        context.sql().append(" AS ").append(context.dialect().identifiers().quote(alias));
    }
}

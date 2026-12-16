package org.byteora.kyra.orm.runtime.dialect;

import org.byteora.kyra.orm.runtime.SqlRequest;

import java.util.function.ToIntFunction;

public interface CountQueryRewriter {
    SqlRequest rewrite(QueryModel queryModel, RenderContext context);

    SqlRequest rewriteRaw(String sql, Object[] args, RenderContext context);

    /** Dialects may resolve wildcard projection widths without depending on a JDBC implementation. */
    default SqlRequest rewriteRaw(String sql, Object[] args, RenderContext context, ToIntFunction<String> projectionWidth) {
        return rewriteRaw(sql, args, context);
    }
}

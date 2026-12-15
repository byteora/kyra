package org.byteora.kyra.orm.runtime.dialect.impl;

import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.dialect.PageClause;
import org.byteora.kyra.orm.runtime.dialect.PagingRenderer;
import org.byteora.kyra.orm.runtime.dialect.RenderContext;

public final class LimitOffsetPagingRenderer implements PagingRenderer {
    @Override
    public void render(PageClause pageClause, RenderContext context) {
        if (pageClause.limit() == null) {
            return;
        }
        Number offset = pageClause.offsetValue();
        if (pageClause.forDataMutation()) {
            var dialect = context.dialect();
            var capabilities = dialect.capabilities();
            if (!capabilities.supportsUpdateLimit() && !capabilities.supportsDeleteLimit()) {
                throw new SqlExecutorException("Dialect " + dialect.id() + " does not support LIMIT on update/delete");
            }
            if (offset != null && dialect.dbType() != DbType.SQLITE) {
                if (offset.longValue() != 0) {
                    throw new SqlExecutorException("Dialect " + dialect.id() + " does not support OFFSET on update/delete");
                }
                offset = null;
            }
        }
        context.sql().append(" LIMIT ?");
        context.args().add(pageClause.limit());
        if (offset != null) {
            context.sql().append(" OFFSET ?");
            context.args().add(offset);
        }
    }
}

package org.byteora.kyra.orm.runtime.dialect.impl;

import org.byteora.kyra.orm.query.UpdateAssignment;
import org.byteora.kyra.orm.runtime.SqlRequest;
import org.byteora.kyra.orm.runtime.dialect.RenderContext;
import org.byteora.kyra.orm.runtime.dialect.UpdateModel;
import org.byteora.kyra.orm.runtime.dialect.UpdateRenderer;

public final class UpdateDefinitionRenderer implements UpdateRenderer {
    @Override
    public SqlRequest render(UpdateModel updateModel, RenderContext context) {
        var definition = updateModel.definition();
        Mutation.UPDATE.begin(updateModel.table(), definition.where(), context);
        StringBuilder sql = context.sql().append(" set ");
        for (int i = 0; i < definition.assignments().size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            UpdateAssignment assignment = definition.assignments().get(i);
            sql.append(context.dialect().identifiers().quote(assignment.column().columnName())).append(" = ");
            assignment.value().appendTo(context);
        }
        return Mutation.finish(definition.where(), context);
    }
}

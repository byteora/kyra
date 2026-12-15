package org.byteora.kyra.orm.runtime.dialect.impl;

import org.byteora.kyra.orm.runtime.SqlRequest;
import org.byteora.kyra.orm.runtime.dialect.DeleteModel;
import org.byteora.kyra.orm.runtime.dialect.DeleteRenderer;
import org.byteora.kyra.orm.runtime.dialect.RenderContext;

public final class DeleteDefinitionRenderer implements DeleteRenderer {
    @Override
    public SqlRequest render(DeleteModel deleteModel, RenderContext context) {
        Mutation.DELETE.begin(deleteModel.table(), deleteModel.where(), context);
        return Mutation.finish(deleteModel.where(), context);
    }
}

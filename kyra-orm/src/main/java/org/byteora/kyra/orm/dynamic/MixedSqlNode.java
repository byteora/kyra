package org.byteora.kyra.orm.dynamic;

import java.util.List;

public final class MixedSqlNode implements DynamicSqlNode {
    private final List<DynamicSqlNode> children;
    final DynamicSqlRenderer.Template template;

    public MixedSqlNode(List<DynamicSqlNode> children) {
        this.children = List.copyOf(children);
        this.template = this.children.stream().allMatch(child -> DynamicSqlRenderer.templateOf(child) != null)
                ? new DynamicSqlRenderer.Template() : null;
    }

    public List<DynamicSqlNode> getChildren() {
        return children;
    }

    @Override
    public String render(DynamicSqlContext context) {
        StringBuilder sql = new StringBuilder();
        for (DynamicSqlNode child : children) {
            sql.append(child.render(context));
        }
        return sql.toString();
    }
}

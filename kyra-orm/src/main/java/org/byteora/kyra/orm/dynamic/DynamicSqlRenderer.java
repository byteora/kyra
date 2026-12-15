package org.byteora.kyra.orm.dynamic;

import org.byteora.kyra.orm.runtime.BoundSql;
import org.byteora.kyra.orm.xml.SqlTemplateParser;

import java.util.Map;

public final class DynamicSqlRenderer {
    private DynamicSqlRenderer() {
    }

    public static BoundSql render(DynamicSqlNode root, Map<String, Object> bindings) {
        Template template = templateOf(root);
        if (template != null) {
            BoundSql parsed = template.get(root);
            return BoundSql.ofTrusted(parsed.getSql(), parsed.getBindings(), bindings);
        }
        DynamicSqlContext context = new DynamicSqlContext(bindings);
        // Top-level <bind> has the same point-in-time semantics as a foreach binding:
        // a later reassignment must not change placeholders already rendered.
        context.pushScope(new DynamicSqlContext.Scope());
        String rawSql = root.render(context);
        BoundSql parsed = SqlTemplateParser.parse(rawSql);
        return BoundSql.ofTrusted(parsed.getSql(), parsed.getBindings(), context.getBindings());
    }

    static Template templateOf(DynamicSqlNode node) {
        if (node instanceof TextSqlNode text) return text.template;
        if (node instanceof MixedSqlNode mixed) return mixed.template;
        return null;
    }

    // Owned by the node, not a global map. Only roots need a parsed template; child
    // nodes still render against the current scope when nested in a dynamic tree.
    static final class Template {
        private volatile BoundSql parsed;

        private BoundSql get(DynamicSqlNode root) {
            BoundSql cached = parsed;
            return cached != null ? cached : initialize(root);
        }

        private synchronized BoundSql initialize(DynamicSqlNode root) {
            if (parsed == null) {
                parsed = SqlTemplateParser.parse(root.render(new DynamicSqlContext(Map.of())));
            }
            return parsed;
        }
    }
}

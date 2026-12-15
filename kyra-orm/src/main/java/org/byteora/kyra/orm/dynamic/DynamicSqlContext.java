package org.byteora.kyra.orm.dynamic;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;

public final class DynamicSqlContext {
    private static final String LOOP_ALIAS = "__frch_";

    // Runtime templates can introduce arbitrary paths. A collision evicts one entry;
    // readers always see a complete key and its read-only parts together.
    private record Path(String expression, String[] parts) {}
    private static final AtomicReferenceArray<Path> PATH_CACHE = new AtomicReferenceArray<>(2048);

    private Map<String, Object> bindings;
    private boolean ownsBindings;
    private final Deque<Scope> scopes = new ArrayDeque<>();
    private int uniqueNumber;

    public DynamicSqlContext(Map<String, Object> bindings) {
        // Share the caller's (freshly built, read-only) parameter map and only copy on first
        // mutation. Statements without <foreach>/<bind> never mutate, so they avoid the copy.
        this.bindings = bindings;
        this.ownsBindings = false;
    }

    public Map<String, Object> getBindings() {
        return bindings;
    }

    public boolean evaluateBoolean(CompiledExpression expression) {
        return ExpressionEvaluator.toBoolean(expression.evaluate(this));
    }

    public Object evaluateValue(CompiledExpression expression) {
        return expression.evaluate(this);
    }

    public Object resolveValue(String expression) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        String[] parts = splitPath(expression);
        String root = parts[0];
        for (Scope scope : scopes) {
            if (scope.values.containsKey(root)) {
                return PropertyAccess.resolvePath(scope.values.get(root), parts, 1);
            }
        }
        return PropertyAccess.resolveParts(bindings, parts);
    }

    public Object resolveFunction(String expression, Object argument) {
        if (expression == null || expression.isBlank()) {
            return null;
        }
        int dot = expression.lastIndexOf('.');
        if (dot < 0) {
            return null;
        }
        Object target = resolveValue(expression.substring(0, dot));
        String methodName = expression.substring(dot + 1);
        return PropertyAccess.invoke(target, methodName, argument);
    }

    public void bind(String name, Object value) {
        if (!scopes.isEmpty()) {
            scopes.peek().add(name, value, null);
            return;
        }
        writableBindings().put(name, value);
    }

    private Map<String, Object> writableBindings() {
        if (!ownsBindings) {
            bindings = new LinkedHashMap<>(bindings);
            ownsBindings = true;
        }
        return bindings;
    }

    public int nextUniqueNumber() {
        return uniqueNumber++;
    }

    public void pushScope(Scope scope) {
        scopes.push(scope);
    }

    public void popScope() {
        scopes.pop();
    }

    static String[] splitPath(String expression) {
        // Runtime aliases scale with the largest loop, not with the number of templates.
        if (expression.startsWith(LOOP_ALIAS) || expression.length() > 256) {
            return computeSplitPath(expression);
        }
        int hash = expression.hashCode();
        int slot = (hash ^ (hash >>> 16)) & (PATH_CACHE.length() - 1);
        Path cached = PATH_CACHE.get(slot);
        if (cached != null && cached.expression().equals(expression)) return cached.parts();
        String[] parts = computeSplitPath(expression);
        PATH_CACHE.set(slot, new Path(expression, parts));
        return parts;
    }

    private static String[] computeSplitPath(String expression) {
        int dot = expression.indexOf('.');
        if (dot < 0) {
            return new String[]{expression};
        }
        if (expression.indexOf('.', dot + 1) < 0) {
            return new String[]{expression.substring(0, dot), expression.substring(dot + 1)};
        }
        List<String> parts = new ArrayList<>();
        int start = 0;
        while (dot >= 0) {
            parts.add(expression.substring(start, dot));
            start = dot + 1;
            dot = expression.indexOf('.', start);
        }
        parts.add(expression.substring(start));
        return parts.toArray(new String[0]);
    }

    String aliasExpression(String expression) {
        int dot = expression.indexOf('.');
        String root = dot < 0 ? expression : expression.substring(0, dot);
        String alias = lookupAlias(root);
        if (alias == null) {
            return expression;
        }
        return dot < 0 ? alias : alias + expression.substring(dot);
    }

    private String lookupAlias(String name) {
        for (Scope scope : scopes) {
            if (!scope.values.containsKey(name)) continue;
            String alias = scope.aliases.get(name);
            if (alias != null) return alias;
            // Only #{...} needs a stable JDBC value. Conditions, ${...} and unused
            // iteration indices can be discarded with the scope.
            do {
                alias = LOOP_ALIAS + name + "_" + nextUniqueNumber();
            } while (bindings.containsKey(alias));
            writableBindings().put(alias, scope.values.get(name));
            scope.aliases.put(name, alias);
            return alias;
        }
        return null;
    }

    public static final class Scope {
        private final Map<String, Object> values = new HashMap<>();
        private final Map<String, String> aliases = new HashMap<>();

        public void add(String name, Object value, String alias) {
            values.put(name, value);
            if (alias == null) aliases.remove(name);
            else aliases.put(name, alias);
        }
    }
}

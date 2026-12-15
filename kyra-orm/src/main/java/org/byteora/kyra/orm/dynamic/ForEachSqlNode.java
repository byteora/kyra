package org.byteora.kyra.orm.dynamic;

import org.byteora.kyra.orm.runtime.internal.SqlText;

import java.lang.reflect.Array;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.Map;

public final class ForEachSqlNode implements DynamicSqlNode {
    private final String collection;
    private final String item;
    private final String index;
    private final String open;
    private final String close;
    private final String separator;
    private final DynamicSqlNode contents;

    public ForEachSqlNode(String collection, String item, String index, String open, String close, String separator, DynamicSqlNode contents) {
        this.collection = collection;
        this.item = item;
        this.index = index;
        this.open = open;
        this.close = close;
        this.separator = separator;
        this.contents = contents;
    }

    public String getCollection() {
        return collection;
    }

    public String getItem() {
        return item;
    }

    public String getIndex() {
        return index;
    }

    public String getOpen() {
        return open;
    }

    public String getClose() {
        return close;
    }

    public String getSeparator() {
        return separator;
    }

    public DynamicSqlNode getContents() {
        return contents;
    }

    @Override
    public String render(DynamicSqlContext context) {
        Iterable<?> iterable = toIterable(context.resolveValue(collection));
        if (iterable == null) {
            return "";
        }
        StringBuilder sql = new StringBuilder();
        boolean emitted = false;
        int ordinal = 0;
        for (Object value : iterable) {
            Object itemValue = value;
            Object indexValue = ordinal;
            if (value instanceof Map.Entry<?, ?> entry) {
                itemValue = entry.getValue();
                indexValue = entry.getKey();
            }
            context.pushScope(new DynamicSqlContext.Scope());
            try {
                if (item != null && !item.isBlank()) {
                    context.bind(item, itemValue);
                }
                if (index != null && !index.isBlank()) {
                    context.bind(index, indexValue);
                }
                String fragment = contents.render(context).trim();
                if (SqlText.contentStart(fragment) < fragment.length()) {
                    String prefix = emitted ? separator : open;
                    if (prefix != null) {
                        sql.append(prefix);
                    }
                    sql.append(SqlText.terminateLineComment(fragment));
                    emitted = true;
                }
            } finally {
                context.popScope();
            }
            ordinal++;
        }
        if (emitted && close != null) {
            sql.append(close);
        }
        return sql.toString();
    }

    private Iterable<?> toIterable(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Iterable<?> iterable) {
            return iterable;
        }
        if (value instanceof Map<?, ?> map) {
            return map.entrySet();
        }
        if (value instanceof Object[] array) {
            return Arrays.asList(array);
        }
        if (value.getClass().isArray()) {
            // Box primitive elements as the loop visits them, without a full-size list.
            int length = Array.getLength(value);
            return new AbstractList<>() {
                @Override public Object get(int index) { return Array.get(value, index); }
                @Override public int size() { return length; }
            };
        }
        throw new IllegalArgumentException("Collection expression '" + collection + "' did not resolve to Iterable, Map, or array");
    }
}

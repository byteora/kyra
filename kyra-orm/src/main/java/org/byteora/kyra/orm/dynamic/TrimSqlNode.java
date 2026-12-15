package org.byteora.kyra.orm.dynamic;

import org.byteora.kyra.orm.runtime.internal.SqlText;

import java.util.List;

public final class TrimSqlNode implements DynamicSqlNode {
    private final String prefix;
    private final String suffix;
    private final List<String> prefixOverrides;
    private final List<String> suffixOverrides;
    private final DynamicSqlNode contents;

    public TrimSqlNode(String prefix, String suffix, List<String> prefixOverrides, List<String> suffixOverrides, DynamicSqlNode contents) {
        this.prefix = prefix;
        this.suffix = suffix;
        this.prefixOverrides = List.copyOf(prefixOverrides);
        this.suffixOverrides = List.copyOf(suffixOverrides);
        this.contents = contents;
    }

    public String getPrefix() {
        return prefix;
    }

    public String getSuffix() {
        return suffix;
    }

    public List<String> getPrefixOverrides() {
        return prefixOverrides;
    }

    public List<String> getSuffixOverrides() {
        return suffixOverrides;
    }

    public DynamicSqlNode getContents() {
        return contents;
    }

    @Override
    public String render(DynamicSqlContext context) {
        String body = contents.render(context).trim();
        String core = trimLeading(body, prefixOverrides);
        core = trimTrailing(core, suffixOverrides);
        if (SqlText.contentStart(core) == core.length()) return "";
        StringBuilder sql = new StringBuilder();
        if (prefix != null && !prefix.isBlank()) {
            sql.append(prefix.trim()).append(' ');
        }
        sql.append(SqlText.terminateLineComment(core));
        if (suffix != null && !suffix.isBlank()) {
            sql.append(' ').append(suffix.trim());
        }
        return sql.toString();
    }

    private static String trimOverride(String body, List<String> overrides, boolean leading) {
        for (String override : overrides) {
            String token = override.trim();
            int start = leading ? 0 : body.length() - token.length();
            if (token.isEmpty() || !body.regionMatches(true, start, token, 0, token.length())) {
                continue;
            }
            int cut = leading ? token.length() : start;
            // Word overrides must not split identifiers; punctuation such as a SET comma still matches.
            if (cut > 0 && cut < body.length()
                    && SqlText.wordChar(body.charAt(cut - 1)) && SqlText.wordChar(body.charAt(cut))) {
                continue;
            }
            return (leading ? body.substring(cut) : body.substring(0, cut)).trim();
        }
        return body;
    }

    private static String trimLeading(String body, List<String> overrides) {
        StringBuilder kept = new StringBuilder();
        String rest = body;
        while (true) {
            int start = SqlText.contentStart(rest);
            kept.append(rest, 0, start);
            String content = rest.substring(start);
            String stripped = trimOverride(content, overrides, true);
            if (stripped.equals(content)) return kept.append(content).toString();
            rest = stripped;
        }
    }

    private static String trimTrailing(String body, List<String> overrides) {
        String suffix = "";
        String rest = body;
        while (true) {
            int end = overrides.isEmpty() ? rest.length() : SqlText.contentEnd(rest, 0);
            String trailing = rest.substring(end);
            String content = rest.substring(0, end);
            String stripped = trimOverride(content, overrides, false);
            if (stripped.equals(content)) return content + trailing + suffix;
            suffix = trailing + suffix;
            rest = stripped;
        }
    }
}

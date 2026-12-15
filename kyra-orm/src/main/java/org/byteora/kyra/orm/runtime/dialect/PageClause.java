package org.byteora.kyra.orm.runtime.dialect;

public record PageClause(
        Number offsetValue,
        Integer limit,
        boolean forDataMutation
) {
    public PageClause {
        if (offsetValue != null && !(offsetValue instanceof Integer) && !(offsetValue instanceof Long)) {
            throw new IllegalArgumentException("Page offset must be an Integer or Long");
        }
    }

    /** Retain the original constructor and accessor for existing dialects. */
    public PageClause(Integer offset, Integer limit, boolean forDataMutation) {
        this((Number) offset, limit, forDataMutation);
    }

    /** Renderers should bind offsetValue() directly to support offsets above Integer.MAX_VALUE. */
    public Integer offset() {
        return offsetValue == null ? null : Math.toIntExact(offsetValue.longValue());
    }
}

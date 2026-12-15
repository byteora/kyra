package org.byteora.kyra.excel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;

/** One entry per merge, regardless of how many rows or columns it spans. */
final class MergeIndex {
    private final List<CellRange> ordered = new ArrayList<>();
    private final TreeMap<Integer, TreeMap<Integer, CellRange>> byColumn = new TreeMap<>();
    private int maxColumnSpan;

    List<CellRange> regions() {
        return Collections.unmodifiableList(ordered);
    }

    boolean add(CellRange range, int flushedThrough) {
        var rows = byColumn.get(range.firstColumn());
        if (rows != null && range.equals(rows.get(range.firstRow()))) return false;
        if (range.firstRow() <= flushedThrough) {
            throw new IllegalStateException("Cannot merge " + range.reference()
                    + ": row " + range.firstRow() + " is already flushed");
        }

        // Ranges with the same starting column have disjoint row intervals.
        // The historical maximum span remains a safe upper bound after removals.
        int left = range.firstColumn() - maxColumnSpan;
        for (var column : byColumn.subMap(left, true, range.lastColumn(), true).values()) {
            var entry = column.floorEntry(range.lastRow());
            while (entry != null && entry.getValue().lastRow() >= range.firstRow()) {
                CellRange other = entry.getValue();
                if (other.lastColumn() >= range.firstColumn()) {
                    throw new IllegalArgumentException("Overlapping merged regions: "
                            + range.reference() + " and " + other.reference());
                }
                entry = column.lowerEntry(entry.getKey());
            }
        }
        byColumn.computeIfAbsent(range.firstColumn(), key -> new TreeMap<>()).put(range.firstRow(), range);
        maxColumnSpan = Math.max(maxColumnSpan, range.lastColumn() - range.firstColumn());
        ordered.add(range);
        return true;
    }

    boolean remove(CellRange range) {
        var rows = byColumn.get(range.firstColumn());
        if (rows == null || !rows.remove(range.firstRow(), range)) return false;
        if (rows.isEmpty()) byColumn.remove(range.firstColumn());
        ordered.remove(range);
        return true;
    }
}

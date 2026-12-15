package org.byteora.kyra.excel;

import java.util.BitSet;
import java.util.Comparator;
import java.util.PriorityQueue;

/** Forward-only sweep of non-overlapping ranges validated by {@link MergeIndex}. */
final class MergedCells {
    private final PriorityQueue<CellRange> pending = new PriorityQueue<>(Comparator.comparingInt(CellRange::firstRow));
    private final PriorityQueue<CellRange> active = new PriorityQueue<>(Comparator.comparingInt(CellRange::lastRow));
    private final BitSet shadows = new BitSet();
    private final BitSet anchors = new BitSet();
    private int row;
    private int lastActiveRow;

    void add(CellRange range) {
        pending.add(range);
    }

    int nextRow() {
        if (row < lastActiveRow) return row + 1;
        return pending.isEmpty() ? -1 : pending.peek().firstRow();
    }

    // Formula inputs may skip rows, including the first or last row of a merge.
    void advanceTo(int row) {
        if (this.row == row) return;
        this.row = row;
        // The top-left cell is visible only on the first row. Between start/end
        // events all other columns retain their coverage, even for very tall merges.
        if (!anchors.isEmpty()) {
            shadows.or(anchors);
            anchors.clear();
        }
        // Expire before activating: the next range can reuse the same columns.
        while (!active.isEmpty() && active.peek().lastRow() < row) {
            CellRange range = active.remove();
            shadows.clear(range.firstColumn(), range.lastColumn() + 1);
        }
        while (!pending.isEmpty() && pending.peek().firstRow() <= row) {
            CellRange range = pending.remove();
            if (range.lastRow() < row) continue;
            active.add(range);
            lastActiveRow = Math.max(lastActiveRow, range.lastRow());
            int start = range.firstColumn();
            if (range.firstRow() == row) {
                if (range.lastRow() > row) anchors.set(start);
                start++;
            }
            shadows.set(start, range.lastColumn() + 1);
        }
    }

    boolean isShadow(int column) {
        return shadows.get(column);
    }

    int nextShadow(int column) {
        return shadows.nextSetBit(column);
    }
}

package org.byteora.kyra.excel;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MergedCellsTest {
    @Test
    void denseAndSparseSweepsMatchDirectCoverageAcrossAdjacentRanges() {
        var random = new Random(42);
        var ranges = new ArrayList<CellRange>();
        for (int col = 1; col <= 64; col += 3) {
            for (int row = 1; row <= 200; ) {
                int end = row + random.nextInt(10);
                ranges.add(new CellRange(row, col, end, col + random.nextInt(3)));
                row = end + 1 + random.nextInt(3);
            }
        }
        Collections.shuffle(ranges, random);
        for (int step : List.of(1, 7, 23)) {
            var sweep = new MergedCells();
            ranges.forEach(sweep::add);
            for (int row = 1; row <= 240; row += step) {
                sweep.advanceTo(row);
                sweep.advanceTo(row);
                var expected = new BitSet();
                for (var range : ranges) {
                    if (range.firstRow() <= row && row <= range.lastRow()) {
                        int start = range.firstColumn() + (row == range.firstRow() ? 1 : 0);
                        expected.set(start, range.lastColumn() + 1);
                    }
                }
                var actual = new BitSet();
                for (int col = sweep.nextShadow(1); col >= 0; col = sweep.nextShadow(col + 1)) {
                    actual.set(col);
                }
                assertEquals(expected, actual, "row " + row + ", step " + step);
            }
            assertEquals(-1, sweep.nextRow());
        }
    }

    @Test
    void streamingAdditionsReuseExpiredColumnsAndSkipEmptyRows() {
        var sweep = new MergedCells();
        sweep.add(CellRange.parse("C3:E4"));
        assertEquals(3, sweep.nextRow());
        sweep.advanceTo(3);
        assertEquals(4, sweep.nextShadow(1));
        sweep.add(CellRange.parse("C5:D5"));
        sweep.add(CellRange.parse("C100:E100"));
        sweep.advanceTo(4);
        assertEquals(3, sweep.nextShadow(1));
        sweep.advanceTo(5);
        assertEquals(4, sweep.nextShadow(1));
        assertEquals(-1, sweep.nextShadow(5));
        assertEquals(100, sweep.nextRow());
        sweep.advanceTo(100);
        assertEquals(4, sweep.nextShadow(1));
        assertEquals(-1, sweep.nextRow());
    }
}

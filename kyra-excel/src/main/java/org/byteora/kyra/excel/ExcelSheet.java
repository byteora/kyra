package org.byteora.kyra.excel;

import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PrimitiveIterator;
import java.util.TreeMap;

public final class ExcelSheet {
    private final ExcelWorkbook workbook;
    private final ExcelWorkbook.SheetInfo info;
    private final Map<String, ExcelCell> cells = new LinkedHashMap<>();
    // Removing a merge must not remove explicitly created rows, cells, or heights.
    private final BitSet rows = new BitSet();
    private final BitSet hiddenRows = new BitSet();
    private final BitSet hiddenColumns = new BitSet();
    private final BitSet mergedRows = new BitSet();
    private final MergeIndex mergedIndex = new MergeIndex();
    // Non-overlapping runs keyed by the first column. A later range replaces what it covers.
    private final TreeMap<Integer, WidthRun> columnWidths = new TreeMap<>();
    private final Map<Integer, Double> rowHeights = new LinkedHashMap<>();

    ExcelSheet(ExcelWorkbook workbook, ExcelWorkbook.SheetInfo info) {
        this.workbook = workbook;
        this.info = info;
    }

    public String name() {
        return info.name();
    }

    ExcelWorkbook.SheetInfo info() {
        return info;
    }

    void loadHiddenRow(int row) {
        rows.set(row);
        hiddenRows.set(row);
    }

    boolean hiddenRow(int row) {
        return hiddenRows.get(row);
    }

    BitSet hiddenColumns() {
        return hiddenColumns;
    }

    public ExcelCell cell(String reference) {
        CellRef cellRef = CellRef.parse(reference);
        return cell(cellRef.row(), cellRef.column());
    }

    /** Appends after the last used row, including rows read from an existing workbook. */
    public SheetRow row() {
        return row1Based(Math.max(1, Math.max(rows.length(), mergedRows.length())), 1);
    }

    public SheetRow row(int index) {
        return row(index, 0);
    }

    public SheetRow row(int rowIndex, int columnIndex) {
        return row1Based(rowIndex + 1, columnIndex + 1);
    }

    public SheetRow row(String startReference) {
        CellRef cellRef = CellRef.parse(startReference);
        return row1Based(cellRef.row(), cellRef.column());
    }

    public boolean hasRow(int index) {
        return hasRow1Based(index + 1);
    }

    public boolean hasRow(String reference) {
        return hasRow1Based(CellRef.parse(reference).row());
    }

    public ExcelSheet width(int columnIndex, double width) {
        return width1Based(columnIndex + 1, width);
    }

    public ExcelSheet width(String columnReference, double width) {
        return width1Based(CellRef.parseColumn(columnReference), width);
    }

    public ExcelSheet height(int rowIndex, double height) {
        return height1Based(rowIndex + 1, height);
    }

    public ExcelSheet height(String rowReference, double height) {
        return height1Based(CellRef.parse(rowReference).row(), height);
    }

    public ExcelCell cell(int row, int column) {
        CellRef.requireValid(row, column);
        rows.set(row);
        String reference = CellRef.toReference(row, column);
        return cells.computeIfAbsent(reference, ignored -> new ExcelCell(this, row, column));
    }

    public Optional<ExcelCell> findCell(String reference) {
        return Optional.ofNullable(cells.get(CellRef.parse(reference).reference()));
    }

    public Optional<ExcelCell> findCell(int row, int column) {
        CellRef.requireValid(row, column);
        return Optional.ofNullable(cells.get(CellRef.toReference(row, column)));
    }

    public ExcelSheet value(String reference, Object value) {
        CellRef ref = CellRef.parse(reference);
        return value(ref.row(), ref.column(), value);
    }

    public ExcelSheet value(int row, int column, Object value) {
        // cell() creates a row and advances the append position, so validate first.
        Object normalized = ExcelCell.normalizeValue(value);
        cell(row, column).setNormalizedValue(normalized);
        return this;
    }

    public ExcelSheet formula(String reference, String formula) {
        String normalized = ExcelCell.normalizeFormula(formula);
        cell(reference).setNormalizedFormula(normalized);
        return this;
    }

    public ExcelSheet merge(String range) {
        return merge(CellRange.parse(range));
    }

    public ExcelSheet merge(int firstRow, int firstColumn, int lastRow, int lastColumn) {
        return merge(new CellRange(firstRow, firstColumn, lastRow, lastColumn));
    }

    public ExcelSheet merge(CellRange range) {
        if (loadMerge(range)) {
            workbook.markDataChanged();
        }
        return this;
    }

    // Merges already present on import are part of the cached formulas' original inputs.
    boolean loadMerge(CellRange range) {
        Objects.requireNonNull(range, "range");
        if (!mergedIndex.add(range, 0)) return false;
        mergedRows.set(range.firstRow(), range.lastRow() + 1);
        return true;
    }

    public ExcelSheet unmerge(String range) {
        CellRange parsed = CellRange.parse(range);
        if (mergedIndex.remove(parsed)) {
            // Disjoint sets of columns can still cover the same rows.
            mergedRows.clear(parsed.firstRow(), parsed.lastRow() + 1);
            for (CellRange remaining : mergedRegions()) {
                int start = Math.max(parsed.firstRow(), remaining.firstRow());
                int end = Math.min(parsed.lastRow(), remaining.lastRow());
                if (start <= end) mergedRows.set(start, end + 1);
            }
            workbook.markDataChanged();
        }
        return this;
    }

    public List<CellRange> mergedRegions() {
        return mergedIndex.regions();
    }

    public Collection<ExcelCell> cells() {
        return Collections.unmodifiableCollection(cells.values());
    }

    ExcelWorkbook workbook() {
        return workbook;
    }

    PrimitiveIterator.OfInt usedRows() {
        if (mergedRows.isEmpty()) return rows.stream().iterator();
        BitSet all = (BitSet) rows.clone();
        all.or(mergedRows);
        return all.stream().iterator();
    }

    void markRow(int row) {
        CellRef.requireValid(row, 1);
        rows.set(row);
    }

    private record WidthRun(int last, double width) {}

    int widthRecordCount() {
        return columnWidths.size();
    }

    void markWidthColumns(BitSet present) {
        columnWidths.forEach((first, run) -> present.set(first, run.last + 1));
    }

    Double widthAt(int column) {
        var run = columnWidths.floorEntry(column);
        return run == null || column > run.getValue().last ? null : run.getValue().width;
    }

    void addWidthSpan(int first, int last, double width) {
        paintWidth(first, last, width);
    }

    ExcelSheet width1Based(int column, double width) {
        CellRef.requireValid(1, column);
        if (!Double.isFinite(width) || width <= 0D) {
            throw new IllegalArgumentException("Column width must be positive");
        }
        paintWidth(column, column, width);
        return this;
    }

    private void paintWidth(int first, int last, double width) {
        var before = columnWidths.floorEntry(first);
        if (before != null && before.getKey() < first && before.getValue().last >= first) {
            int oldLast = before.getValue().last;
            double oldWidth = before.getValue().width;
            columnWidths.put(before.getKey(), new WidthRun(first - 1, oldWidth));
            if (oldLast > last) columnWidths.put(last + 1, new WidthRun(oldLast, oldWidth));
        }
        int tailLast = -1;
        double tailWidth = 0;
        var covered = columnWidths.tailMap(first).entrySet().iterator();
        while (covered.hasNext()) {
            var entry = covered.next();
            if (entry.getKey() > last) break;
            int oldLast = entry.getValue().last;
            double oldWidth = entry.getValue().width;
            covered.remove();
            if (oldLast > last) {
                tailLast = oldLast;
                tailWidth = oldWidth;
                break;
            }
        }
        if (tailLast >= 0) columnWidths.put(last + 1, new WidthRun(tailLast, tailWidth));
        int runFirst = first;
        int runLast = last;
        var previous = columnWidths.floorEntry(first - 1);
        if (previous != null && previous.getValue().last == first - 1 && previous.getValue().width == width) {
            runFirst = previous.getKey();
            columnWidths.remove(runFirst);
        }
        var next = columnWidths.ceilingEntry(last + 1);
        if (next != null && next.getKey() == last + 1 && next.getValue().width == width) {
            runLast = next.getValue().last;
            columnWidths.remove(next.getKey());
        }
        columnWidths.put(runFirst, new WidthRun(runLast, width));
    }

    Map<Integer, Double> rowHeights() {
        return Collections.unmodifiableMap(rowHeights);
    }

    ExcelSheet height1Based(int row, double height) {
        CellRef.requireValid(row, 1);
        if (!Double.isFinite(height) || height <= 0D) {
            throw new IllegalArgumentException("Row height must be positive");
        }
        rows.set(row);
        rowHeights.put(row, height);
        return this;
    }

    private SheetRow row1Based(int row, int column) {
        CellRef.requireValid(row, column);
        rows.set(row);
        return new SheetRow(this, row, column);
    }

    private boolean hasRow1Based(int row) {
        CellRef.requireValid(row, 1);
        return rows.get(row) || mergedRows.get(row);
    }
}

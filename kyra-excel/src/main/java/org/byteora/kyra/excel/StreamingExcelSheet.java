package org.byteora.kyra.excel;

import java.io.IOException;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A forward-only worksheet. Rows are accumulated in a bounded XML batch before
 * being sent to the xlsx ZIP stream.
 */
public final class StreamingExcelSheet {
    private final StreamingExcelWorkbook workbook;
    private final String name;
    private final SheetXmlWriter writer;
    private final Map<Integer, Double> columnWidths = new LinkedHashMap<>();
    private final MergeIndex mergedIndex = new MergeIndex();
    private StreamingSheetRow pendingRow;
    private int nextRow = 1;
    private boolean rowsStarted;
    private boolean finished;

    StreamingExcelSheet(StreamingExcelWorkbook workbook, String name, SheetXmlWriter writer) {
        this.workbook = workbook;
        this.name = name;
        this.writer = writer;
    }

    public String name() {
        return name;
    }

    public StreamingExcelSheet width(int columnIndex, double width) {
        return width1Based(columnIndex + 1, width);
    }

    public StreamingExcelSheet width(String columnReference, double width) {
        return width1Based(CellRef.parseColumn(columnReference), width);
    }

    public StreamingSheetRow row() throws IOException {
        workbook.ensureCurrent(this);
        CellRef.requireValid(nextRow, 1);
        flushPendingRow();
        pendingRow = new StreamingSheetRow(this, nextRow++);
        return pendingRow;
    }

    public StreamingExcelSheet row(Cell... cells) throws IOException {
        Objects.requireNonNull(cells, "cells");
        CellRef.requireSpace(1, cells.length);
        row().cell(cells);
        return this;
    }

    public StreamingExcelSheet merge(String range) {
        return merge(CellRange.parse(range));
    }

    public StreamingExcelSheet merge(CellRange range) {
        workbook.ensureCurrent(this);
        Objects.requireNonNull(range, "range");
        if (mergedIndex.add(range, writer.flushedRow())) {
            writer.addMerge(range);
        }
        return this;
    }

    void finish() throws IOException {
        if (finished) {
            return;
        }
        flushPendingRow();
        writer.finish(mergedIndex.regions());
        finished = true;
    }

    int styleIndex(CellStyle style) {
        return workbook.styleIndex(style);
    }

    private StreamingExcelSheet width1Based(int column, double width) {
        workbook.ensureCurrent(this);
        if (rowsStarted) {
            throw new IllegalStateException("Column widths must be configured before the first row");
        }
        CellRef.requireValid(1, column);
        if (!Double.isFinite(width) || width <= 0D) {
            throw new IllegalArgumentException("Column width must be positive");
        }
        columnWidths.put(column, width);
        return this;
    }

    private void flushPendingRow() throws IOException {
        if (!rowsStarted) {
            writer.start(null, columnWidths, new BitSet());
            rowsStarted = true;
        }
        if (pendingRow == null) {
            return;
        }
        pendingRow.writeTo(writer);
        pendingRow.markFlushed();
        pendingRow = null;
    }
}

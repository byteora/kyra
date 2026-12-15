package org.byteora.kyra.excel;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Builds one row for a {@link StreamingExcelSheet}.
 */
public final class StreamingSheetRow {
    private final StreamingExcelSheet sheet;
    private final int row;
    private final List<PositionedCell> cells = new ArrayList<>();
    private int nextColumn = 1;
    private Double height;
    private boolean flushed;

    StreamingSheetRow(StreamingExcelSheet sheet, int row) {
        this.sheet = sheet;
        this.row = row;
    }

    public int row() {
        return row;
    }

    public StreamingSheetRow cell(Cell... cells) {
        ensureMutable();
        Objects.requireNonNull(cells, "cells");
        CellRef.requireSpace(nextColumn, cells.length);
        for (Cell cell : cells) {
            if (cell != null) {
                // Snapshot now: callers may reuse a mutable Cell with a different style before flush.
                CellStyle style = cell.cellStyle();
                int styleIndex = style.equals(CellStyle.DEFAULT) ? 0 : sheet.styleIndex(style);
                Object value = cell.value();
                if (value != null || cell.formula() != null || styleIndex != 0) {
                    this.cells.add(new PositionedCell(nextColumn, value, cell.formula(), styleIndex));
                }
            }
            nextColumn++;
        }
        return this;
    }

    public StreamingSheetRow height(double height) {
        ensureMutable();
        if (!Double.isFinite(height) || height <= 0D) {
            throw new IllegalArgumentException("Row height must be positive");
        }
        this.height = height;
        return this;
    }

    public StreamingSheetRow skip() {
        return skip(1);
    }

    public StreamingSheetRow skip(int count) {
        ensureMutable();
        nextColumn = CellRef.skipColumns(nextColumn, count);
        return this;
    }

    void writeTo(SheetXmlWriter writer) throws IOException {
        writer.startRow(row, height);
        for (PositionedCell cell : cells) {
            writer.cell(cell.column(), cell.styleIndex(), cell.value(), cell.formula());
        }
        writer.endRow();
    }

    void markFlushed() {
        flushed = true;
        cells.clear();
    }

    private void ensureMutable() {
        if (flushed) {
            throw new IllegalStateException("Row is already flushed: " + row);
        }
    }

    private record PositionedCell(int column, Object value, String formula, int styleIndex) {
    }
}

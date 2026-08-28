package org.byteora.kyra.excel;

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
        for (Cell cell : cells) {
            CellRef.requireValid(row, nextColumn);
            this.cells.add(new PositionedCell(nextColumn++, cell == null ? Cell.blank() : cell));
        }
        return this;
    }

    public StreamingSheetRow height(double height) {
        ensureMutable();
        if (height <= 0D) {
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
        if (count < 0) {
            throw new IllegalArgumentException("Skip count must not be negative");
        }
        CellRef.requireValid(row, nextColumn + count);
        nextColumn += count;
        return this;
    }

    String toXml() {
        StringBuilder xml = new StringBuilder("<row r=\"").append(row).append("\"");
        if (height != null) {
            xml.append(" ht=\"")
                    .append(XlsxWriter.formatDouble(height))
                    .append("\" customHeight=\"1\"");
        }
        xml.append(">");
        for (PositionedCell positioned : cells) {
            appendCell(xml, positioned.column(), positioned.cell());
        }
        return xml.append("</row>").toString();
    }

    void markFlushed() {
        flushed = true;
        cells.clear();
    }

    private void appendCell(StringBuilder xml, int column, Cell cell) {
        Object value = cell.value();
        String formula = normalizeFormula(cell.formula());
        CellStyle style = cell.cellStyle();
        int styleIndex = style.equals(CellStyle.DEFAULT) ? 0 : sheet.styleIndex(style);
        if (value == null && formula == null && styleIndex == 0) {
            return;
        }

        xml.append("<c r=\"").append(CellRef.toReference(row, column)).append("\"");
        if (styleIndex > 0) {
            xml.append(" s=\"").append(styleIndex).append("\"");
        }
        if (formula == null && value instanceof String) {
            xml.append(" t=\"inlineStr\"");
        } else if (formula == null && value instanceof Boolean) {
            xml.append(" t=\"b\"");
        }
        xml.append(">");
        if (formula != null) {
            xml.append("<f>").append(XmlSupport.escape(formula)).append("</f>");
            if (value instanceof Number number) {
                xml.append("<v>").append(XlsxWriter.formatNumber(number)).append("</v>");
            }
        } else {
            appendValue(xml, value);
        }
        xml.append("</c>");
    }

    private static void appendValue(StringBuilder xml, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof String string) {
            xml.append("<is><t");
            if (!string.isEmpty()
                    && (Character.isWhitespace(string.charAt(0))
                    || Character.isWhitespace(string.charAt(string.length() - 1)))) {
                xml.append(" xml:space=\"preserve\"");
            }
            xml.append(">").append(XmlSupport.escape(string)).append("</t></is>");
        } else if (value instanceof Boolean bool) {
            xml.append("<v>").append(bool ? 1 : 0).append("</v>");
        } else if (value instanceof Number number) {
            xml.append("<v>").append(XlsxWriter.formatNumber(number)).append("</v>");
        } else {
            xml.append("<is><t>").append(XmlSupport.escape(value.toString())).append("</t></is>");
        }
    }

    private static String normalizeFormula(String formula) {
        if (formula == null) {
            return null;
        }
        String normalized = formula.strip();
        if (normalized.startsWith("=")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Formula must not be empty");
        }
        return normalized;
    }

    private void ensureMutable() {
        if (flushed) {
            throw new IllegalStateException("Row is already flushed: " + row);
        }
    }

    private record PositionedCell(int column, Cell cell) {
    }
}

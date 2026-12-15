package org.byteora.kyra.excel;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.Collection;
import java.util.Map;
import java.util.zip.ZipOutputStream;

/** Writes rows and merged placeholders in column order, in bounded batches for both workbook APIs. */
final class SheetXmlWriter {
    private static final int XML_BATCH_SIZE = 256 * 1024;
    private static final int MAX_RETAINED_CHARS = 64 * 1024;
    private final OutputStreamWriter writer;
    private final boolean selected;
    private final char[] chars = new char[8192];
    private StringBuilder xml = new StringBuilder(512);
    private final MergedCells merges = new MergedCells();
    private int row;
    private int nextShadow;

    SheetXmlWriter(ZipOutputStream zip, boolean selected) {
        this.selected = selected;
        writer = new OutputStreamWriter(new BufferedOutputStream(zip, XML_BATCH_SIZE), StandardCharsets.UTF_8);
    }

    void start(String dimension, ExcelSheet sheet) {
        XlsxWriter.appendSheetStart(xml, dimension, sheet, selected);
    }

    void start(String dimension, Map<Integer, Double> widths, BitSet hiddenColumns) {
        XlsxWriter.appendSheetStart(xml, dimension, widths, hiddenColumns, selected);
    }

    int flushedRow() {
        return row;
    }

    void addMerge(CellRange range) {
        merges.add(range);
    }

    void startRow(int row, Double height) {
        startRow(row, height, false);
    }

    void startRow(int row, Double height, boolean hidden) {
        this.row = row;
        merges.advanceTo(row);
        nextShadow = merges.nextShadow(1);
        XlsxWriter.appendRowStart(xml, row, height, hidden);
    }

    void cell(ExcelCell cell, FormulaCache formulas) throws IOException {
        if (writeShadowsThrough(cell.column(), cell.styleIndex())) return;
        String formula = cell.formula().orElse(null);
        Object value = formula == null ? cell.valueForWrite() : formulas.evaluate(cell, formula, 0);
        appendCell(cell.column(), cell.styleIndex(), value, formula);
    }

    void cell(int column, int styleIndex, Object value, String formula) throws IOException {
        if (writeShadowsThrough(column, styleIndex)) return;
        appendCell(column, styleIndex, value, formula);
    }

    private void appendCell(int column, int styleIndex, Object value, String formula) throws IOException {
        XlsxWriter.appendCell(xml, row, column, styleIndex, value, formula);
        // A single wide row may exceed the heap. Drain into the buffered encoder, not the disk.
        if (xml.length() >= chars.length) writeXml();
    }

    // Fill sparse gaps and replace any covered real cell with a styled blank.
    private boolean writeShadowsThrough(int column, int styleIndex) throws IOException {
        while (nextShadow >= 0 && nextShadow <= column) {
            boolean covered = nextShadow == column;
            XlsxWriter.appendCellStart(xml, row, nextShadow, covered ? styleIndex : 0);
            xml.append("/>");
            if (xml.length() >= chars.length) writeXml();
            nextShadow = merges.nextShadow(nextShadow + 1);
            if (covered) return true;
        }
        return false;
    }

    void endRow() throws IOException {
        writeShadowsThrough(CellRef.MAX_COLUMN, 0);
        xml.append("</row>");
        if (xml.length() >= chars.length) writeXml();
    }

    void finish(Collection<CellRange> mergedRegions) throws IOException {
        // Predeclared streaming merges can extend beyond the last supplied row.
        for (int next = merges.nextRow(); next >= 0; next = merges.nextRow()) {
            startRow(next, null);
            endRow();
        }
        xml.append("</sheetData>");
        if (!mergedRegions.isEmpty()) {
            xml.append("<mergeCells count=\"").append(mergedRegions.size()).append("\">");
            for (CellRange range : mergedRegions) {
                xml.append("<mergeCell ref=\"").append(range.reference()).append("\"/>");
                if (xml.length() >= chars.length) writeXml();
            }
            xml.append("</mergeCells>");
        }
        xml.append("</worksheet>");
        writeXml();
        // The workbook owns the ZIP stream and closes this entry after finish().
        writer.flush();
    }

    private void writeXml() throws IOException {
        // Writer.append(StringBuilder) would allocate a String for every batch.
        for (int start = 0; start < xml.length(); start += chars.length) {
            int count = Math.min(chars.length, xml.length() - start);
            xml.getChars(start, start + count, chars, 0);
            writer.write(chars, 0, count);
        }
        if (xml.capacity() > MAX_RETAINED_CHARS) {
            xml = new StringBuilder(512);
        } else {
            xml.setLength(0);
        }
    }
}

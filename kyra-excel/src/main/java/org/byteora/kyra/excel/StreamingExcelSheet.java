package org.byteora.kyra.excel;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipOutputStream;

/**
 * A forward-only worksheet. Rows are accumulated in a bounded XML batch before
 * being sent to the xlsx ZIP stream.
 */
public final class StreamingExcelSheet {
    private static final int XML_BATCH_SIZE = 256 * 1024;

    private final StreamingExcelWorkbook workbook;
    private final String name;
    private final ZipOutputStream zip;
    private final ByteArrayOutputStream xmlBatch = new ByteArrayOutputStream(XML_BATCH_SIZE);
    private final Map<Integer, Double> columnWidths = new LinkedHashMap<>();
    private final List<CellRange> mergedRegions = new ArrayList<>();
    private StreamingSheetRow pendingRow;
    private int nextRow = 1;
    private boolean rowsStarted;
    private boolean finished;

    StreamingExcelSheet(StreamingExcelWorkbook workbook, String name, ZipOutputStream zip) {
        this.workbook = workbook;
        this.name = name;
        this.zip = zip;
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
        flushPendingRow();
        CellRef.requireValid(nextRow, 1);
        rowsStarted = true;
        pendingRow = new StreamingSheetRow(this, nextRow++);
        return pendingRow;
    }

    public StreamingExcelSheet row(Cell... cells) throws IOException {
        row().cell(cells);
        return this;
    }

    public StreamingExcelSheet merge(String range) {
        return merge(CellRange.parse(range));
    }

    public StreamingExcelSheet merge(CellRange range) {
        workbook.ensureCurrent(this);
        Objects.requireNonNull(range, "range");
        if (!mergedRegions.contains(range)) {
            mergedRegions.add(range);
        }
        return this;
    }

    void open() throws IOException {
        write(XlsxWriter.xmlHeader()
                + "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" "
                + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
                + "<sheetViews><sheetView tabSelected=\"1\" workbookViewId=\"0\">"
                + "<selection activeCell=\"A1\" sqref=\"A1\"/>"
                + "</sheetView></sheetViews><sheetFormatPr defaultRowHeight=\"15\"/>");
    }

    void finish() throws IOException {
        if (finished) {
            return;
        }
        flushPendingRow();
        write("</sheetData>");
        if (!mergedRegions.isEmpty()) {
            StringBuilder xml = new StringBuilder("<mergeCells count=\"")
                    .append(mergedRegions.size())
                    .append("\">");
            for (CellRange range : mergedRegions) {
                xml.append("<mergeCell ref=\"").append(range.reference()).append("\"/>");
            }
            write(xml.append("</mergeCells>").toString());
        }
        write("</worksheet>");
        flushBatch();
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
        if (width <= 0D) {
            throw new IllegalArgumentException("Column width must be positive");
        }
        columnWidths.put(column, width);
        return this;
    }

    private void flushPendingRow() throws IOException {
        if (!rowsStarted) {
            appendColumns();
            write("<sheetData>");
            rowsStarted = true;
        }
        if (pendingRow == null) {
            return;
        }
        write(pendingRow.toXml());
        pendingRow.markFlushed();
        pendingRow = null;
    }

    private void appendColumns() throws IOException {
        if (columnWidths.isEmpty()) {
            return;
        }
        StringBuilder xml = new StringBuilder("<cols>");
        for (Map.Entry<Integer, Double> entry : columnWidths.entrySet()) {
            xml.append("<col min=\"")
                    .append(entry.getKey())
                    .append("\" max=\"")
                    .append(entry.getKey())
                    .append("\" width=\"")
                    .append(XlsxWriter.formatDouble(entry.getValue()))
                    .append("\" customWidth=\"1\"/>");
        }
        write(xml.append("</cols>").toString());
    }

    private void write(String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length >= XML_BATCH_SIZE) {
            flushBatch();
            zip.write(bytes);
            return;
        }
        if (xmlBatch.size() + bytes.length > XML_BATCH_SIZE) {
            flushBatch();
        }
        xmlBatch.write(bytes);
    }

    private void flushBatch() throws IOException {
        if (xmlBatch.size() == 0) {
            return;
        }
        xmlBatch.writeTo(zip);
        xmlBatch.reset();
    }
}

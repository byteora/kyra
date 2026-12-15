package org.byteora.kyra.excel;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes an xlsx workbook incrementally without retaining worksheet rows in memory.
 *
 * <p>Sheets must be written in order. Starting another sheet closes the previous
 * sheet, and a closed sheet cannot be modified.</p>
 */
public final class StreamingExcelWorkbook implements AutoCloseable {
    private static final int OUTPUT_BUFFER_SIZE = 64 * 1024;

    private final ZipOutputStream zip;
    private final List<ExcelWorkbook.SheetInfo> sheets = new ArrayList<>();
    private final Set<String> normalizedSheetNames = new HashSet<>();
    private final StyleRegistry styles = new StyleRegistry();
    private StreamingExcelSheet currentSheet;
    private boolean closed;

    StreamingExcelWorkbook(OutputStream outputStream) {
        Objects.requireNonNull(outputStream, "outputStream");
        this.zip = new ZipOutputStream(
                new BufferedOutputStream(outputStream, OUTPUT_BUFFER_SIZE),
                StandardCharsets.UTF_8
        );
    }

    public StreamingExcelSheet sheet(String name) throws IOException {
        ensureOpen();
        String sheetName = ExcelWorkbook.validateSheetName(name);
        String normalized = ExcelWorkbook.sheetKey(sheetName);
        if (normalizedSheetNames.contains(normalized)) {
            throw new IllegalArgumentException("Duplicate sheet name: " + sheetName);
        }
        closeCurrentSheet();
        zip.putNextEntry(new ZipEntry("xl/worksheets/sheet" + (sheets.size() + 1) + ".xml"));
        normalizedSheetNames.add(normalized);
        sheets.add(new ExcelWorkbook.SheetInfo(sheetName, "visible"));
        currentSheet = new StreamingExcelSheet(this, sheetName, new SheetXmlWriter(zip, sheets.size() == 1));
        return currentSheet;
    }

    int styleIndex(CellStyle style) {
        return styles.indexOf(style);
    }

    void ensureCurrent(StreamingExcelSheet sheet) {
        ensureOpen();
        if (currentSheet != sheet) {
            throw new IllegalStateException("Sheet is already closed: " + sheet.name());
        }
    }

    private void closeCurrentSheet() throws IOException {
        if (currentSheet != null) {
            currentSheet.finish();
            zip.closeEntry();
            currentSheet = null;
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Workbook is already closed");
        }
    }

    @Override
    public void close() throws IOException {
        if (closed) {
            return;
        }
        IOException failure = null;
        try {
            closeCurrentSheet();
            if (sheets.isEmpty()) {
                sheet("Sheet1");
                closeCurrentSheet();
            }
            XlsxWriter.writeWorkbookParts(zip, sheets, styles.styles(), false, 0);
        } catch (IOException ex) {
            failure = ex;
        } finally {
            closed = true;
            try {
                zip.close();
            } catch (IOException closeFailure) {
                if (failure == null) {
                    failure = closeFailure;
                } else {
                    failure.addSuppressed(closeFailure);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}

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
    private final List<String> sheetNames = new ArrayList<>();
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
        closeCurrentSheet();
        String sheetName = ExcelWorkbook.validateSheetName(name);
        if (!normalizedSheetNames.add(sheetName.toLowerCase(java.util.Locale.ROOT))) {
            throw new IllegalArgumentException("Duplicate sheet name: " + sheetName);
        }
        sheetNames.add(sheetName);
        zip.putNextEntry(new ZipEntry("xl/worksheets/sheet" + sheetNames.size() + ".xml"));
        currentSheet = new StreamingExcelSheet(this, sheetName, zip);
        currentSheet.open();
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
            if (sheetNames.isEmpty()) {
                sheet("Sheet1");
                closeCurrentSheet();
            }
            XlsxWriter.put(zip, "[Content_Types].xml", XlsxWriter.contentTypes(sheetNames.size()));
            XlsxWriter.put(zip, "_rels/.rels", XlsxWriter.packageRelationships());
            XlsxWriter.put(zip, "docProps/core.xml", XlsxWriter.coreProperties());
            XlsxWriter.put(zip, "docProps/app.xml", XlsxWriter.appProperties(sheetNames));
            XlsxWriter.put(zip, "xl/workbook.xml", XlsxWriter.workbookXml(sheetNames));
            XlsxWriter.put(
                    zip,
                    "xl/_rels/workbook.xml.rels",
                    XlsxWriter.workbookRelationships(sheetNames.size())
            );
            XlsxWriter.put(zip, "xl/styles.xml", XlsxWriter.stylesXml(styles.styles()));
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

package org.byteora.kyra.excel;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;

/**
 * Standalone, not a JUnit test. From the repository root:
 * <pre>
 * bash gradlew :kyra-excel:testClasses
 * java -Xmx64m -cp kyra-excel/build/classes/java/main:kyra-excel/build/classes/java/test org.byteora.kyra.excel.StreamingReportStress
 * </pre>
 */
public final class StreamingReportStress {
    private static final int DATA_ROWS = 1_000_000;
    private static final int LAST_ROW = DATA_ROWS + 1;

    public static void main(String[] args) throws Exception {
        Path output = Files.createTempFile("kyra-report-", ".xlsx");
        try {
            verifyLocalXmlInput(output);
            verifyWideRow(output);
            verifyTallMerges();
            long start = System.nanoTime();
            writeReport(output);
            long written = System.nanoTime();
            verifyReport(output);
            long verified = System.nanoTime();
            verifyPublicReader(output);
            System.out.printf(Locale.ROOT,
                    "Verified %,d rows (1 header + %,d data), D%d=%s; %,d bytes, max heap %,d bytes, write %.3fs, verify %.3fs%n",
                    LAST_ROW, DATA_ROWS, LAST_ROW, BigDecimal.valueOf(2L * DATA_ROWS, 2),
                    Files.size(output), Runtime.getRuntime().maxMemory(),
                    (written - start) / 1e9, (verified - written) / 1e9);
        } finally {
            Files.deleteIfExists(output);
        }
    }

    private static void verifyPublicReader(Path output) throws IOException {
        int[] visited = {0};
        try (var reader = KyraExcel.readRows(output)) {
            reader.rows("Report", row -> {
                if (row.row() != ++visited[0] || row.size() != 4) throw new AssertionError("Bad row " + row.row());
                if (row.row() > 1 && ((Number) row.value(1)).longValue() != row.row() - 1L) {
                    throw new AssertionError("Unexpected id at row " + row.row());
                }
                if (row.row() == LAST_ROW && (!"item-1000000".equals(row.value(2))
                        || ((Number) row.value(4)).doubleValue() != 20_000d)) {
                    throw new AssertionError("Incorrect final data row");
                }
                return true;
            });
        }
        if (visited[0] != LAST_ROW) throw new AssertionError("Missing rows: " + visited[0]);
        System.out.printf(Locale.ROOT, "Verified KyraExcel.readRows: %,d rows%n", visited[0]);
    }

    private static void verifyLocalXmlInput(Path output) throws IOException {
        // Pad outside the document element: isolate ZIP/XML buffering from the size of the DOM.
        try (var zip = new ZipOutputStream(Files.newOutputStream(output))) {
            zip.putNextEntry(new ZipEntry("xl/workbook.xml"));
            zip.write("""
                    <workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                    <sheets><sheet name="Data" r:id="r1"/></sheets></workbook>""".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("xl/_rels/workbook.xml.rels"));
            zip.write("""
                    <Relationships><Relationship Id="r1" Target="worksheets/sheet1.xml"/></Relationships>"""
                    .getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("xl/worksheets/sheet1.xml"));
            byte[] padding = " ".repeat(8192).getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 72 * 128; i++) zip.write(padding);
            zip.write("""
                    <worksheet><sheetData><row><c><v>42</v></c></row></sheetData></worksheet>"""
                    .getBytes(StandardCharsets.UTF_8));
        }
        Object value = KyraExcel.open(output).sheet("Data").cell("A1").value();
        if (!Long.valueOf(42).equals(value)) throw new AssertionError("Bad local XML read: " + value);
        System.out.println("Verified local XML input: 72 MiB padding, one cell");
    }

    private static void verifyWideRow(Path output) throws Exception {
        // The uncompressed XML of just this row exceeds the entire test heap.
        int columns = 1024;
        String text = "汉&🚀".repeat(8191);
        try (var book = KyraExcel.stream(output)) {
            var row = book.sheet("Wide").row();
            Cell shared = Cell.text(text);
            for (int i = 0; i < columns; i++) row.cell(shared);
        }
        try (var zip = new ZipFile(output.toFile());
             var input = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml"))) {
            var reader = XMLInputFactory.newDefaultFactory().createXMLStreamReader(input);
            int count = 0;
            try {
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.getLocalName().equals("t")) {
                        if (!text.equals(reader.getElementText())) throw new AssertionError("Corrupt cell " + count);
                        count++;
                    }
                }
            } finally {
                reader.close();
            }
            if (count != columns) throw new AssertionError("Wrong column count: " + count);
            System.out.println("Verified wide row: " + count + " cells, " + text.length() + " UTF-16 units each");
        }
    }

    private static void verifyTallMerges() {
        // Measure the shared merge sweep in isolation, without writing 100M placeholder cells.
        int columns = 1024;
        int rows = 100_000;
        var merges = new MergedCells();
        for (int col = 1; col <= columns; col++) {
            merges.add(new CellRange(1, col, rows, col));
        }
        long start = System.nanoTime();
        for (int row = 1; row <= rows; row++) {
            if (merges.nextRow() != row) throw new AssertionError("Missing merged row " + row);
            merges.advanceTo(row);
            if (merges.isShadow(1 + row % columns) != (row > 1)) {
                throw new AssertionError("Incorrect merge coverage on row " + row);
            }
        }
        if (merges.nextRow() != -1) throw new AssertionError("Unexpected extra merged row");
        System.out.printf(Locale.ROOT, "Verified merge sweep: %,d vertical ranges over %,d rows in %.3f ms%n",
                columns, rows, (System.nanoTime() - start) / 1e6);
    }

    private static void writeReport(Path output) throws IOException {
        CellStyle amountStyle = CellStyle.builder().numberFormat("#,##0.00").build();
        try (StreamingExcelWorkbook workbook = KyraExcel.stream(output)) {
            StreamingExcelSheet sheet = workbook.sheet("Report").width("B", 20);
            sheet.row(Cell.text("ID"), Cell.text("Item"), Cell.text("Amount"), Cell.text("Double"));
            for (int id = 1; id <= DATA_ROWS; id++) {
                sheet.row(Cell.number(id), Cell.text("item-" + id),
                        Cell.number(BigDecimal.valueOf(id, 2)).style(amountStyle),
                        Cell.formula("=C" + (id + 1) + "*2", BigDecimal.valueOf(2L * id, 2)).style(amountStyle));
            }
        }
    }

    private static void verifyReport(Path output) throws Exception {
        XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (ZipFile zip = new ZipFile(output.toFile());
             InputStream input = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml"))) {
            XMLStreamReader xml = factory.createXMLStreamReader(input);
            try {
                int rows = 0;
                String cell = null;
                Map<String, String> last = new HashMap<>();
                while (xml.hasNext()) {
                    if (xml.next() != XMLStreamConstants.START_ELEMENT) {
                        continue;
                    }
                    String tag = xml.getLocalName();
                    if ("row".equals(tag)) {
                        int index = Integer.parseInt(xml.getAttributeValue(null, "r"));
                        if (index != ++rows) {
                            throw new AssertionError("Expected row " + rows + ", got " + index);
                        }
                    } else if (rows == LAST_ROW) {
                        switch (tag) {
                            case "c" -> cell = xml.getAttributeValue(null, "r");
                            case "t", "v", "f" -> last.put(cell + ":" + tag, xml.getElementText());
                        }
                    }
                }
                Map<String, String> expected = Map.of(
                        "A" + LAST_ROW + ":v", Integer.toString(DATA_ROWS),
                        "B" + LAST_ROW + ":t", "item-" + DATA_ROWS,
                        "C" + LAST_ROW + ":v", BigDecimal.valueOf(DATA_ROWS, 2).toPlainString(),
                        "D" + LAST_ROW + ":f", "C" + LAST_ROW + "*2",
                        "D" + LAST_ROW + ":v", BigDecimal.valueOf(2L * DATA_ROWS, 2).toPlainString());
                if (rows != LAST_ROW || !expected.equals(last)) {
                    throw new AssertionError("Unexpected report: rows=" + rows + ", last=" + last);
                }
            } finally {
                xml.close();
            }
        }
    }
}

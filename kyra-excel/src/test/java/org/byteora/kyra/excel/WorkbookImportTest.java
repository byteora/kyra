package org.byteora.kyra.excel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkbookImportTest {
    private static final String DATA = "<sheet name=\"Data\" rel:id=\"data\"/>";

    @Test
    void keepsHiddenSheetsAndSelectsOnlyAVisibleTabAfterEdits() throws IOException {
        String sheets = """
                <sheet name="Source" state="veryHidden" rel:id="data"/>
                <sheet name="Notes" state="hidden" rel:id="notes"/>
                <sheet name="Report" rel:id="report"/>
                <sheet name="Other" rel:id="other"/>""";
        for (int requested : List.of(0, 3, 100)) {
            int active = requested == 3 ? 3 : 2;
            var book = read("<bookViews><workbookView activeTab=\"" + requested + "\"/></bookViews>", sheets,
                    "<sheetData><row><c><v>42</v></c></row></sheetData>");
            book.sheet("Report").value("A1", 1);
            var bytes = new ByteArrayOutputStream();
            reopen(book).write(bytes);
            var workbook = xmlPart(bytes, "xl/workbook.xml");
            var tabs = XmlSupport.child(workbook, "sheets");
            var iterator = XmlSupport.children(tabs, "sheet").iterator();
            assertEquals("veryHidden", iterator.next().getAttribute("state"));
            assertEquals("hidden", iterator.next().getAttribute("state"));
            var views = XmlSupport.child(workbook, "bookViews");
            assertEquals(String.valueOf(active), XmlSupport.child(views, "workbookView").getAttribute("activeTab"));
            for (int i = 0; i < 4; i++) assertSelected(bytes, i + 1, i == active);
            assertEquals(42L, reopen(book).sheet("Source").cell("A1").value());
        }
    }

    @Test
    void rejectsAllHiddenSheetsAndUnknownVisibilityInsteadOfExposingData() {
        for (String state : List.of("hidden", "veryHidden", "unknown")) {
            String sheet = "<sheet name=\"Data\" rel:id=\"data\" state=\"" + state + "\"/>";
            assertThrows(IOException.class, () -> read("", sheet, "<sheetData/>"));
        }
    }

    @Test
    void newStreamingWorkbookDoesNotGroupEveryWorksheet() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var stream = KyraExcel.stream(bytes)) {
            stream.sheet("First").row(Cell.text("one"));
            stream.sheet("Second").row(Cell.text("two"));
        }
        assertSelected(bytes, 1, true);
        assertSelected(bytes, 2, false);
    }

    @Test
    void preservesHiddenRowsAndColumnsWithAndWithoutDimensions() throws IOException {
        var book = read("", DATA, """
                <cols><col min="2" max="6" hidden="true"/><col min="9" max="10" hidden="1" width="12"/>
                  <col min="12" max="12" hidden="false" width="20"/></cols>
                <sheetData><row r="3" ht="22" hidden="1"><c><v>9</v></c></row>
                  <row r="4" hidden="true"/><row r="5" hidden="0"/></sheetData>""");
        book.sheet("Data").width("D", 16).value("A4", "new");
        var bytes = new ByteArrayOutputStream();
        reopen(book).write(bytes);
        var root = xmlPart(bytes, "xl/worksheets/sheet1.xml");
        var rows = XmlSupport.children(XmlSupport.child(root, "sheetData"), "row").iterator();
        var first = rows.next();
        assertEquals("1", first.getAttribute("hidden"));
        assertEquals("22", first.getAttribute("ht"));
        assertEquals("1", rows.next().getAttribute("hidden"));
        assertFalse(rows.next().hasAttribute("hidden"));
        var cols = XmlSupport.children(XmlSupport.child(root, "cols"), "col").iterator();
        for (String expected : List.of("2:3:1:", "4:4:1:16", "5:6:1:", "9:10:1:12", "12:12::20")) {
            var col = cols.next();
            assertEquals(expected, col.getAttribute("min") + ":" + col.getAttribute("max") + ":"
                    + col.getAttribute("hidden") + ":" + col.getAttribute("width"));
        }
        assertFalse(cols.hasNext());
    }

    @Test
    void columnWidthRangesStayCompactWhenOneColumnIsOverridden() throws Exception {
        var book = read("", DATA, """
                <cols><col min="1" max="16384" width="8.5"/>
                  <col min="3" max="6" width="9"/></cols><sheetData/>""");
        book.sheet("Data").width("D", 16);
        assertTrue(book.sheet("Data").widthRecordCount() < 10, "width storage");
        var bytes = new ByteArrayOutputStream();
        reopen(book).write(bytes);
        var cols = XmlSupport.children(XmlSupport.child(xmlPart(bytes, "xl/worksheets/sheet1.xml"), "cols"), "col");
        var actual = new ArrayList<String>();
        cols.forEach(col -> actual.add(col.getAttribute("min") + ":" + col.getAttribute("max") + ":"
                + col.getAttribute("width")));
        assertEquals(List.of("1:2:8.5", "3:3:9", "4:4:16", "5:6:9", "7:16384:8.5"), actual);
    }

    @Test
    void overlappingColumnWidthsKeepOnlyTheResolvedRuns() throws Exception {
        var book = read("", DATA, """
                <cols>
                  <col min="1" max="1" width="5"/>
                  <col min="2" max="2" width="5"/>
                  <col min="3" max="4" width="5"/>
                  <col min="1" max="10" width="3"/>
                  <col min="4" max="6" width="9"/>
                  <col min="5" max="5" width="3"/>
                </cols><sheetData/>""");
        var sheet = book.sheet("Data");
        // Later ranges replace earlier ones, and adjacent equal widths stay one run.
        assertEquals(5, sheet.widthRecordCount());
        sheet.width("E", 3);
        assertEquals(5, sheet.widthRecordCount());
        var bytes = new ByteArrayOutputStream();
        reopen(book).write(bytes);
        var cols = XmlSupport.children(XmlSupport.child(xmlPart(bytes, "xl/worksheets/sheet1.xml"), "cols"), "col");
        var actual = new ArrayList<String>();
        cols.forEach(col -> actual.add(col.getAttribute("min") + ":" + col.getAttribute("max") + ":"
                + col.getAttribute("width")));
        assertEquals(List.of("1:3:3", "4:4:9", "5:5:3", "6:6:9", "7:10:3"), actual);
    }

    private static void assertSelected(ByteArrayOutputStream bytes, int sheet, boolean selected) throws IOException {
        var root = xmlPart(bytes, "xl/worksheets/sheet" + sheet + ".xml");
        var views = XmlSupport.child(root, "sheetViews");
        assertEquals(selected, "1".equals(XmlSupport.child(views, "sheetView").getAttribute("tabSelected")));
    }

    private static org.w3c.dom.Element xmlPart(ByteArrayOutputStream bytes, String name) throws IOException {
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (name.equals(entry.getName())) return XmlSupport.parse(zip, true);
            }
        }
        throw new AssertionError("Missing " + name);
    }

    @Test
    void fileAndStreamFollowCustomStringAndStylePartsRegardlessOfZipOrder(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("custom.xlsx");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            part(zip, "sheets/data.xml", """
                    <worksheet><sheetData><row><c t="s"><v>0</v></c><c s="1"><v>7</v></c></row></sheetData></worksheet>""");
            part(zip, "xl/workbook.xml", """
                    <workbook xmlns:rel="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                    <sheets>%s</sheets></workbook>""".formatted(DATA));
            part(zip, "resources/text.xml", "<sst><si><t>hello</t></si></sst>");
            part(zip, "xl/format.xml", "<styleSheet><cellXfs><xf/><xf numFmtId=\"14\"/></cellXfs></styleSheet>");
            part(zip, "xl/_rels/workbook.xml.rels", """
                    <Relationships>
                      <Relationship Id="data" Target="/sheets/data.xml"/>
                      <Relationship Id="s" Target="../resources/text.xml" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings"/>
                      <Relationship Id="f" Target="format.xml" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles"/>
                    </Relationships>""");
        }
        for (var book : List.of(KyraExcel.open(file), KyraExcel.read(Files.newInputStream(file)))) {
            var sheet = book.sheet("Data");
            assertEquals("hello", sheet.cell("A1").value());
            assertEquals("m/d/yy", sheet.cell("B1").style().numberFormat());
        }
    }

    @Test
    void richTextExcludesPhoneticGuidesAndHonorsExplicitlyDisabledFontFlags() throws IOException {
        var book = read("", DATA, """
                <sheetData><row>
                  <c t="s" s="2"><v>0</v></c>
                  <c t="inlineStr"><is><r><t>東</t></r><r><t>京</t></r>
                    <rPh sb="0" eb="2"><t>とうきょう</t></rPh></is></c>
                </row></sheetData>""");
        for (var data : List.of(book.sheet("Data"), reopen(book).sheet("Data"))) {
            assertEquals("漢字", data.cell("A1").value());
            assertEquals("東京", data.cell("B1").value());
            assertEquals(FontStyle.DEFAULT, data.cell("A1").style().font());
        }
    }

    @Test
    void rejectsMissingSheetDataAndMalformedTypedValues() {
        assertThrows(IOException.class, () -> read("", DATA, "<cols/>"));
        assertThrows(IOException.class, () -> read("", DATA,
                "<sheetData><row><c t=\"b\"><v>2</v></c></row></sheetData>"));
        for (String index : List.of("1", "-1", "bad")) {
            IOException failure = assertThrows(IOException.class, () -> read("", DATA,
                    "<sheetData><row><c t=\"s\"><v>" + index + "</v></c></row></sheetData>"));
            assertTrue(failure.getMessage().contains("A1"));
        }
    }

    @Test
    void resolvesRelativePartTargetsAgainstWorkbookLocation() throws IOException {
        var book = read("", "<sheet name=\"Data\" rel:id=\"relative\"/>",
                "<sheetData><row><c><v>7</v></c></row></sheetData>");
        assertEquals(7L, book.sheet("Data").cell("A1").value());
    }

    @Test
    void dateSystemSurvivesEditsWithoutReinterpretingNumericValues() throws IOException {
        var epoch = LocalDate.of(1904, 1, 1);
        var date = Cell.date(epoch);
        var noon = Cell.datetime(epoch.plusDays(1).atTime(LocalTime.NOON));
        for (String flag : List.of("true", "1")) {
            var book = read("<workbookPr date1904=\"" + flag + "\"/>", DATA, """
                    <sheetData><row><c s="1"><v>0</v></c><c><v>1462</v></c></row></sheetData>""");
            var sheet = book.sheet("Data");
            sheet.row().cell(date, noon, Cell.time(LocalTime.NOON), Cell.number(1462).numberFormat("yyyy-mm-dd"));
            assertEquals(0D, sheet.cell("A2").value());
            assertEquals(1.5D, sheet.cell("B2").value());

            var saved = reopen(book);
            var data = saved.sheet("Data");
            assertEquals(0L, data.cell("A1").value());
            assertEquals("m/d/yy", data.cell("A1").style().numberFormat());
            assertEquals(1462L, data.cell("B1").value());
            assertEquals(0L, data.cell("A2").value());
            assertEquals(1.5D, data.cell("B2").value());
            assertEquals(0.5D, data.cell("C2").value());
            assertEquals(1462L, data.cell("D2").value());
            saved.sheet("New").row().cell(date);
            assertEquals(0D, saved.sheet("New").cell("A1").value());
        }
        var standard = read("<workbookPr date1904=\"0\"/>", DATA, "<sheetData/>");
        standard.sheet("Data").row().cell(date, noon);
        assertEquals(1462D, standard.sheet("Data").cell("A1").value());
        assertEquals(1463.5D, standard.sheet("Data").cell("B1").value());
    }

    @Test
    void resolvesRelationshipsByNamespaceEvenWhenAnotherPrefixIsNamedR() throws IOException {
        var book = read("", "<sheet name=\"Sales\" r:id=\"wrong\" rel:id=\"data\"/>",
                "<sheetData><row><c><v>42</v></c></row></sheetData>");
        assertEquals(List.of("Sales"), book.sheets().stream().map(ExcelSheet::name).toList());
        assertEquals(42L, book.sheet("Sales").cell("A1").value());
    }

    @Test
    void rejectsMissingRelationshipsAndPartsInsteadOfReturningPartialOrInventedSheets() {
        for (String broken : List.of("<sheet name=\"Bad\"/>", "<sheet name=\"Bad\" r:id=\"data\"/>",
                "<sheet name=\"Bad\" rel:id=\"unknown\"/>", "<sheet name=\"Bad\" rel:id=\"missing\"/>")) {
            var error = assertThrows(IOException.class, () -> read("", DATA + broken, "<sheetData/>"));
            assertTrue(error.getMessage().contains("Bad"));
        }
        assertThrows(IOException.class, () -> read("", "", "<sheetData/>"));
    }

    @Test
    void infersOmittedRowNumbersFromCellReferencesIncludingImplicitNeighbours() throws IOException {
        var sheet = read("", DATA, """
                <sheetData>
                  <row ht="23"><c><v>1</v></c><c r="C9"><v>2</v></c><c><v>3</v></c></row>
                  <row><c><v>4</v></c></row>
                </sheetData>""").sheet("Data");
        assertEquals(1L, sheet.cell("A9").value());
        assertEquals(2L, sheet.cell("C9").value());
        assertEquals(3L, sheet.cell("D9").value());
        assertEquals(4L, sheet.cell("A10").value());
        assertEquals(23D, sheet.rowHeights().get(9));
        assertTrue(!sheet.hasRow("A1"));
        assertEquals(11, sheet.row().row());
    }

    @Test
    void rejectsConflictingCoordinatesInsteadOfOverwritingExistingData() {
        for (String rows : List.of(
                "<row r=\"3\"><c r=\"A4\"/></row>",
                "<row r=\"x\"><c/></row>",
                "<row r=\"1\"/><row r=\"1\"/>",
                "<row><c r=\"C1\"><v>1</v></c><c r=\"C1\"><v>2</v></c></row>",
                "<row><c r=\"A2\"/><c r=\"B3\"/></row>",
                "<row><c r=\"XFD1\"/><c/></row>",
                "<row><c r=\"bad\"/></row>")) {
            IOException ex = assertThrows(IOException.class, () -> read("", DATA, "<sheetData>" + rows + "</sheetData>"), rows);
            assertTrue(ex.getMessage().contains("Data"), ex::getMessage);
        }
    }

    @Test
    void extensionElementsCannotReplaceWorksheetRowsOrCellValues() throws IOException {
        var sheet = read("", DATA, """
                <ext:sheetData xmlns:ext="urn:extra"><ext:row/></ext:sheetData>
                <sheetData xmlns:ext="urn:extra">
                  <ext:row><ext:c><ext:v>5</ext:v></ext:c></ext:row>
                  <row><ext:c/><c><ext:v>99</ext:v><v>42</v></c></row>
                </sheetData>""").sheet("Data");
        assertEquals(42L, sheet.cell("A1").value());
        assertEquals(1, sheet.cells().size());
    }

    @Test
    void overlappingMergedRegionsReportBothAddressesOnImport() {
        var error = assertThrows(IOException.class, () -> read("", DATA, """
                <sheetData/><mergeCells><mergeCell ref="A3:F3"/><mergeCell ref="B1:B5"/></mergeCells>
                """));
        assertTrue(error.getMessage().contains("A3:F3"), error::getMessage);
        assertTrue(error.getMessage().contains("B1:B5"), error::getMessage);
    }

    @Test
    void unmergeAfterImportReleasesPlaceholderRowsButKeepsExplicitEmptyRows() throws IOException {
        var book = KyraExcel.create();
        book.sheet("Data").row("A5");
        book.sheet("Data").merge("A10:C40");
        var data = reopen(book).sheet("Data");
        data.unmerge("A10:C40");
        assertTrue(data.hasRow("A5"));
        assertTrue(!data.hasRow("A40"));
        assertEquals(6, data.row().row());
    }

    @Test
    void writerGeneratedMergePlaceholdersStaySparseAfterReopening() throws IOException {
        var book = KyraExcel.create();
        book.sheet("Data").merge("B1:Z1000");
        var sheet = reopen(book).sheet("Data");
        assertTrue(sheet.cells().isEmpty());
        assertTrue(sheet.findCell("Z1000").isEmpty());
        assertEquals(List.of(CellRange.parse("B1:Z1000")), sheet.mergedRegions());
        assertTrue(sheet.hasRow("B500"));
        assertEquals(1001, sheet.row().row());
    }

    @Test
    void skipsOnlyEmptyShadowsAndAdvancesImplicitColumns() throws IOException {
        var sheet = read("", DATA, """
                <sheetData>
                  <row><c/><c/><c s="0"> </c><c s="1"/><c><f>1+2</f></c>
                    <c><v>0</v></c><c t="inlineStr"><is><t>text</t></is></c><c/><c><v>9</v></c></row>
                  <row r="3" ht="22"><c r="H3"/><c><v>10</v></c></row>
                </sheetData>
                <mergeCells><mergeCell ref="B1:H3"/></mergeCells>""").sheet("Data");
        assertTrue(sheet.findCell("A1").isPresent());
        assertTrue(sheet.findCell("B1").isPresent());
        assertTrue(sheet.findCell("C1").isEmpty());
        assertEquals("m/d/yy", sheet.findCell("D1").orElseThrow().style().numberFormat());
        assertEquals("1+2", sheet.findCell("E1").orElseThrow().formula().orElseThrow());
        assertEquals(0L, sheet.cell("F1").value());
        assertEquals("text", sheet.cell("G1").value());
        assertTrue(sheet.findCell("H1").isEmpty());
        assertEquals(9L, sheet.cell("I1").value());
        assertTrue(sheet.hasRow("A2"));
        assertEquals(22D, sheet.rowHeights().get(3));
        assertTrue(sheet.findCell("H3").isEmpty());
        assertEquals(10L, sheet.cell("I3").value());
    }

    private static ExcelWorkbook reopen(ExcelWorkbook book) throws IOException {
        var output = new ByteArrayOutputStream();
        book.write(output);
        return KyraExcel.read(new ByteArrayInputStream(output.toByteArray()));
    }

    @Test
    void streamAndWorkbookAgreeOnSparseRichTextAndStringCaches(@TempDir Path dir) throws IOException {
        byte[] data = workbookBytes("", DATA, """
                <sheetData><row><c t="str"><v>  padded  </v></c>
                  <c r="B7" t="inlineStr"><is><r><t>North</t></r><r><t>East</t></r><rPh><t>ignored</t></rPh></is></c>
                  <c t="s"><v>0</v></c></row></sheetData>""");
        Path path = Files.write(dir.resolve("sparse.xlsx"), data);
        var sheet = KyraExcel.open(path).sheet("Data");
        assertEquals("NorthEast", sheet.cell("B7").value());
        for (boolean file : List.of(true, false)) {
            try (var reader = file ? KyraExcel.readRows(path) : KyraExcel.readRows(new ByteArrayInputStream(data))) {
                var rows = new ArrayList<ExcelStreamRow>();
                reader.rows("Data", rows::add);
                assertEquals(1, rows.size());
                var row = rows.getFirst();
                assertEquals(7, row.row());
                for (int col = 1; col <= 3; col++) {
                    assertEquals(sheet.cell(CellRef.toReference(7, col)).value(), row.value(col));
                }
            }
        }
    }

    @Test
    void streamingRejectsConflictingCoordinates() throws IOException {
        for (String rows : List.of("<row r='1'><c r='A2'/></row>", "<row><c r='A1'/><c r='A1'/></row>",
                "<row r='1'/><row r='1'/>", "<row r='0'/>")) {
            var data = workbookBytes("", DATA, "<sheetData>" + rows + "</sheetData>");
            try (var reader = KyraExcel.readRows(new ByteArrayInputStream(data))) {
                assertThrows(IOException.class, () -> reader.rows("Data", row -> true));
            }
        }
    }

    private static ExcelWorkbook read(String properties, String sheets, String worksheet) throws IOException {
        return KyraExcel.read(new ByteArrayInputStream(workbookBytes(properties, sheets, worksheet)));
    }

    private static byte[] workbookBytes(String properties, String sheets, String worksheet) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            part(zip, "xl/workbook.xml", """
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                        xmlns:r="urn:unrelated" xmlns:rel="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      %s<sheets>%s</sheets>
                    </workbook>""".formatted(properties, sheets));
            part(zip, "xl/_rels/workbook.xml.rels", """
                    <Relationships>
                      <Relationship Id="data" Target="worksheets/sheet1.xml"/>
                      <Relationship Id="notes" Target="worksheets/sheet2.xml"/>
                      <Relationship Id="report" Target="worksheets/sheet3.xml"/>
                      <Relationship Id="other" Target="worksheets/sheet4.xml"/>
                      <Relationship Id="relative" Target="./worksheets/../worksheets/sheet1.xml"/>
                      <Relationship Id="missing" Target="worksheets/missing.xml"/>
                    </Relationships>""");
            part(zip, "xl/sharedStrings.xml", """
                    <sst><si><t>漢字</t><rPh sb="0" eb="2"><t>かんじ</t></rPh></si></sst>""");
            part(zip, "xl/styles.xml", """
                    <styleSheet><fonts><font/><font><b val="0"/><i val="false"/><u val="none"/></font></fonts>
                      <cellXfs><xf/><xf numFmtId="14"/><xf fontId="1"/></cellXfs></styleSheet>""");
            part(zip, "xl/worksheets/sheet1.xml", "<worksheet>" + worksheet + "</worksheet>");
            for (int i = 2; i <= 4; i++) {
                part(zip, "xl/worksheets/sheet" + i + ".xml", "<worksheet><sheetData/></worksheet>");
            }
        }
        return output.toByteArray();
    }

    private static void part(ZipOutputStream zip, String name, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}

package org.byteora.kyra.excel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KyraExcelTest {
    @TempDir
    Path tempDir;

    @Test
    void shouldCreateWorkbookWithoutDefaultSheet() {
        ExcelWorkbook workbook = KyraExcel.create();

        assertTrue(workbook.sheets().isEmpty());
    }

    @Test
    void shouldWriteAndReadBasicWorkbookParts() throws Exception {
        ExcelWorkbook workbook = KyraExcel.create();
        ExcelSheet sheet = workbook.sheet("Sheet 1");
        assertEquals(1, workbook.sheets().size());
        CellStyle header = CellStyle.builder()
                .font(FontStyle.builder()
                        .bold(true)
                        .color("#FFFFFF")
                        .build())
                .fillColor("#4472C4")
                .horizontalAlignment("center")
                .verticalAlignment("center")
                .wrapText(true)
                .build();

        sheet.value("A1", "Name")
                .value("B1", "Amount")
                .value("C1", "Currency")
                .value("A2", "Book")
                .value("B2", 12.5D)
                .formula("B3", "SUM(B2:B2)")
                .merge("A1:B1");
        sheet.cell("A1").style(header);
        sheet.cell("B2").numberFormat("#,##0.00");

        Path output = tempDir.resolve("sample.xlsx");
        workbook.save(output);

        ExcelWorkbook loaded = KyraExcel.open(output);
        ExcelSheet loadedSheet = loaded.sheet("Sheet 1");

        assertEquals("Name", loadedSheet.cell("A1").value());
        assertEquals("Book", loadedSheet.cell("A2").value());
        assertEquals(12.5D, (Double) loadedSheet.cell("B2").value(), 0.001D);
        assertEquals("SUM(B2:B2)", loadedSheet.cell("B3").formula().orElseThrow());
        assertEquals("A1:B1", loadedSheet.mergedRegions().getFirst().reference());
        assertEquals("#,##0.00", loadedSheet.cell("B2").style().numberFormat());
        assertTrue(loadedSheet.cell("A1").style().font().bold());
        assertEquals("FF4472C4", loadedSheet.cell("A1").style().fillColor());
    }

    @Test
    void shouldNotWriteSkippedMergeCellsIntoPackageParts() throws Exception {
        ExcelWorkbook workbook = KyraExcel.create();
        ExcelSheet sheet = workbook.sheet("Sheet1");
        sheet.value("A1", "Name")
                .value("B1", "Amount")
                .merge("A1:B1");

        Path output = tempDir.resolve("merged.xlsx");
        workbook.save(output);

        try (ZipFile zipFile = new ZipFile(output.toFile())) {
            assertNull(zipFile.getEntry("xl/sharedStrings.xml"));
            String worksheet = new String(
                    zipFile.getInputStream(zipFile.getEntry("xl/worksheets/sheet1.xml")).readAllBytes());
            assertTrue(worksheet.contains("Name"));
            assertTrue(!worksheet.contains("Amount"));
            assertTrue(worksheet.contains("<c r=\"B1\"/>"));
        }
    }

    @Test
    void shouldWriteEmptyPlaceholdersForMergedCells() throws Exception {
        ExcelWorkbook workbook = KyraExcel.create();
        workbook.sheet("Sheet1")
                .value("A1", "Name")
                .merge("A1:B1");

        Path output = tempDir.resolve("merged-placeholder.xlsx");
        workbook.save(output);

        try (ZipFile zipFile = new ZipFile(output.toFile())) {
            String worksheet = new String(
                    zipFile.getInputStream(zipFile.getEntry("xl/worksheets/sheet1.xml")).readAllBytes());
            assertTrue(worksheet.contains("<c r=\"B1\"/>"));
        }
    }

    @Test
    void mergesWriteSparsePlaceholdersWithoutChangingCellsOrSummingShadows() throws Exception {
        var book = KyraExcel.create();
        var sheet = book.sheet("Report").merge("B1:Z1000");
        var file = tempDir.resolve("sparse.xlsx");
        book.save(file);
        assertTrue(sheet.cells().isEmpty());
        var empty = worksheetXml(file);
        assertTrue(empty.contains("<dimension ref=\"B1:Z1000\"/>"));
        assertTrue(empty.contains("<row r=\"1\"><c r=\"C1\"/>"));
        assertTrue(empty.contains("<row r=\"1000\"><c r=\"B1000\"/>"));
        assertTrue(empty.contains("<c r=\"Z1000\"/></row>"));

        sheet.formula("A1", "SUM(B1:AA1000)").value("B1", 4).value("C1", 7).value("AA1000", 2);
        sheet.cell("Z999").formula("C1*2").numberFormat("0.00");
        book.save(file);
        assertEquals(5, sheet.cells().size());
        assertTrue(sheet.findCell("B500").isEmpty());
        assertEquals(7, sheet.cell("C1").value());
        assertEquals("C1*2", sheet.cell("Z999").formula().orElseThrow());
        var xml = worksheetXml(file);
        assertTrue(xml.contains("<f>SUM(B1:AA1000)</f><v>6</v>"));
        assertTrue(xml.contains("<c r=\"B1\"><v>4</v></c><c r=\"C1\"/><c r=\"D1\"/>"));
        assertTrue(xml.contains("<c r=\"Z999\" s=\"1\"/></row>"));
        assertTrue(xml.contains("<c r=\"Z1000\"/><c r=\"AA1000\"><v>2</v></c>"));
    }

    @Test
    void streamingMergesMatchPendingAndPredeclaredInMemoryMerges() throws Exception {
        Cell[] first = {Cell.number(1), Cell.number(2).style(Style.bold()), Cell.number(3)};
        Cell[] second = {Cell.text("keep"), Cell.formula("A1*2", 2).numberFormat("0.00")};
        var book = KyraExcel.create();
        var sheet = book.sheet("Report").merge("XFC100:XFD100").merge("A2:C4").merge("A1:B1");
        sheet.row("A1").cell(first);
        sheet.row("A2").cell(second).skip().cell(Cell.number(5));
        sheet.row("A3").cell(Cell.number(6));
        var regular = tempDir.resolve("merged-regular.xlsx");
        book.save(regular);

        var streamed = tempDir.resolve("merged-streamed.xlsx");
        try (var stream = KyraExcel.stream(streamed)) {
            var report = stream.sheet("Report").merge("XFC100:XFD100").merge("A2:C4");
            report.row(first).merge("A1:B1");
            report.row().cell(second).skip().cell(Cell.number(5));
            report.merge("B1:A1"); // A duplicate remains a no-op after flushing.
            var failure = assertThrows(IllegalStateException.class, () -> report.merge("C1:D2"));
            assertTrue(failure.getMessage().contains("flushed"));
            report.row(Cell.number(6));
        }
        var streamedXml = worksheetXml(streamed);
        assertEquals(worksheetXml(regular).replace("<dimension ref=\"A1:XFD100\"/>", ""), streamedXml);
        assertTrue(streamedXml.contains("<c r=\"C4\"/>"));
        assertTrue(streamedXml.contains("<c r=\"XFD100\"/>"));
        var saved = KyraExcel.open(streamed).sheet("Report");
        assertEquals(1L, saved.cell("A1").value());
        assertNull(saved.cell("B1").value());
        assertTrue(saved.cell("B1").style().font().bold());
        assertTrue(saved.cell("B2").formula().isEmpty());
        assertEquals("0.00", saved.cell("B2").style().numberFormat());
        assertNull(saved.cell("A3").value());
        assertTrue(saved.findCell("C4").isEmpty());
        assertTrue(saved.findCell("XFD100").isEmpty());
    }

    @Test
    void manyOutOfOrderStreamingMergesKeepDeclarationOrderAndExpireByRow() throws Exception {
        var file = tempDir.resolve("many-merges.xlsx");
        try (var stream = KyraExcel.stream(file)) {
            var sheet = stream.sheet("Report");
            for (int row = 5000; row > 0; row -= 2) {
                sheet.merge(new CellRange(row, 1, row, 2));
            }
            for (int row = 1; row <= 5000; row++) {
                sheet.row(Cell.number(row), Cell.number(row));
            }
        }
        var xml = worksheetXml(file);
        assertTrue(xml.contains("<c r=\"B2\"/></row>"));
        assertTrue(xml.contains("<c r=\"B4999\"><v>4999</v></c>"));
        assertTrue(xml.contains("<c r=\"B5000\"/></row>"));
        assertTrue(xml.contains("<mergeCells count=\"2500\"><mergeCell ref=\"A5000:B5000\"/>"));
        assertTrue(xml.contains("<mergeCell ref=\"A2:B2\"/></mergeCells>"));
    }

    @Test
    void shouldWriteCachedValueForSimpleSumFormula() throws Exception {
        ExcelWorkbook workbook = KyraExcel.create();
        ExcelSheet sheet = workbook.sheet("Sheet1");
        sheet.value("B2", 12.5D)
                .formula("B3", "SUM(B2:B2)");

        Path output = tempDir.resolve("formula.xlsx");
        workbook.save(output);

        try (ZipFile zipFile = new ZipFile(output.toFile())) {
            String worksheet = new String(
                    zipFile.getInputStream(zipFile.getEntry("xl/worksheets/sheet1.xml")).readAllBytes());
            assertTrue(worksheet.contains("<c r=\"B3\"><f>SUM(B2:B2)</f><v>12.5</v></c>"));
        }
    }

    @Test
    void shouldPreserveExactNumbersAndExplicitFormulaCachesInBothWriters() throws Exception {
        long id = 9_007_199_254_740_993L;
        BigDecimal amount = new BigDecimal("1E+20");
        Cell[] cells = {
                Cell.number(id), Cell.number(amount),
                Cell.formula(" =A1 ", id), Cell.formula("=B1", amount),
                Cell.number(new BigInteger("-9223372036854775809")),
                Cell.number(new BigDecimal("9007199254740993.001")),
                Cell.number(1e20D), Cell.number(42.0F),
                Cell.text(" <&> ").style(Style.bold()), Cell.formula("=A1<2")
        };
        Path regular = tempDir.resolve("numbers.xlsx");
        ExcelWorkbook workbook = KyraExcel.create();
        workbook.sheet("Report").width("A", 18).row().height(24).cell(cells);
        workbook.save(regular);

        Path streamed = tempDir.resolve("numbers-streamed.xlsx");
        try (StreamingExcelWorkbook stream = KyraExcel.stream(streamed)) {
            stream.sheet("Report").width("A", 18).row().height(24).cell(cells);
        }

        String xml = worksheetXml(regular);
        assertEquals(xml.replace("<dimension ref=\"A1:J1\"/>", ""), worksheetXml(streamed));
        assertTrue(xml.contains("<c r=\"A1\"><v>9007199254740993</v></c>"));
        assertTrue(xml.contains("<c r=\"B1\"><v>100000000000000000000</v></c>"));
        assertTrue(xml.contains("<c r=\"C1\"><f>A1</f><v>9007199254740993</v></c>"));
        assertTrue(xml.contains("<c r=\"D1\"><f>B1</f><v>100000000000000000000</v></c>"));
        assertTrue(xml.contains("<c r=\"E1\"><v>-9223372036854775809</v></c>"));
        assertTrue(xml.contains("<c r=\"F1\"><v>9007199254740993.001</v></c>"));
        assertTrue(xml.contains("<c r=\"G1\"><v>1.0E20</v></c>"));
        assertTrue(xml.contains("<c r=\"H1\"><v>42</v></c>"));
        assertTrue(xml.contains("<t xml:space=\"preserve\"> &lt;&amp;&gt; </t>"));
        assertTrue(xml.contains("<c r=\"J1\"><f>A1&lt;2</f></c>"));
    }

    @Test
    void shouldComputeExactSumOnlyWhenRowsAreAvailableAndCacheIsMissing() throws Exception {
        Cell[] cells = {
                Cell.number(9_007_199_254_740_993L), Cell.number(BigDecimal.TEN.pow(20)),
                Cell.formula("=SUM(A1:B1)"), Cell.formula("=SUM(A1:B1)", 7)
        };
        Path regular = tempDir.resolve("sum.xlsx");
        ExcelWorkbook workbook = KyraExcel.create();
        workbook.sheet("Report").row().cell(cells);
        workbook.save(regular);
        Path streamed = tempDir.resolve("sum-streamed.xlsx");
        try (StreamingExcelWorkbook stream = KyraExcel.stream(streamed)) {
            stream.sheet("Report").row(cells);
        }

        String regularXml = worksheetXml(regular);
        String streamedXml = worksheetXml(streamed);
        assertTrue(regularXml.contains("<c r=\"C1\"><f>SUM(A1:B1)</f><v>100009007199254740993</v></c>"));
        assertTrue(streamedXml.contains("<c r=\"C1\"><f>SUM(A1:B1)</f></c>"));
        String explicit = "<c r=\"D1\"><f>SUM(A1:B1)</f><v>7</v></c>";
        assertTrue(regularXml.contains(explicit));
        assertTrue(streamedXml.contains(explicit));
    }

    private static String worksheetXml(Path path) throws Exception {
        try (ZipFile zip = new ZipFile(path.toFile())) {
            return new String(zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).readAllBytes(),
                    StandardCharsets.UTF_8);
        }
    }

    @Test
    void shouldUseBuiltInNumberFormatIds() throws Exception {
        ExcelWorkbook workbook = KyraExcel.create();
        workbook.sheet("Sheet1").cell("A1")
                .value(12.5D)
                .numberFormat("#,##0.00");

        Path output = tempDir.resolve("number-format.xlsx");
        workbook.save(output);

        try (ZipFile zipFile = new ZipFile(output.toFile())) {
            String styles = new String(zipFile.getInputStream(zipFile.getEntry("xl/styles.xml")).readAllBytes());
            assertTrue(styles.contains("numFmtId=\"4\""));
            assertTrue(!styles.contains("<numFmts"));
        }
    }

    @Test
    void shouldSupportModernRowCellSyntax() throws Exception {
        ExcelWorkbook workbook = KyraExcel.create();
        ExcelSheet sheet = workbook.sheet("Sheet1");
        sheet.width("A", 18)
                .width("B", 12)
                .height(0, 24);
        sheet.row(0)
                .height(24)
                .cell(
                Cell.text("Name").style(
                        Style.bold(),
                        Style.fontColor("#FFFFFF"),
                        Style.fillColor("#4472C4"),
                        Style.align(HorizontalAlign.CENTER, VerticalAlign.CENTER),
                        Style.wrapText()),
                Cell.decimal(0.111D, 2),
                Cell.percent(0.12D),
                Cell.currency(19.9D),
                Cell.date(LocalDate.of(2026, 5, 20)),
                Cell.time(LocalTime.of(9, 30, 15)),
                Cell.datetime(LocalDateTime.of(2026, 5, 20, 9, 30, 15)),
                Cell.formula("SUM(B1:B1)", 0.111D)
                );
        sheet.row(1).cell(
                Cell.text("Book"),
                Cell.date("2026-05-20", "yyyy-MM-dd", "yyyy-mm-dd"),
                Cell.time("09:30:15", "HH:mm:ss", "hh:mm:ss"),
                Cell.datetime("2026-05-20 09:30:15", "yyyy-MM-dd HH:mm:ss", "yyyy-mm-dd hh:mm:ss")
        );
        sheet.row("M1").cell(Cell.text("Test"));
        sheet.merge("M1:P1");

        Path output = tempDir.resolve("modern.xlsx");
        workbook.save(output);
        ExcelWorkbook loaded = KyraExcel.open(output);
        ExcelSheet loadedSheet = loaded.sheet("Sheet1");

        assertEquals("Name", loadedSheet.cell("A1").value());
        assertEquals("Book", loadedSheet.cell("A2").value());
        assertEquals("0.00", loadedSheet.cell("B1").style().numberFormat());
        assertEquals("0.00%", loadedSheet.cell("C1").style().numberFormat());
        assertEquals("\"¥\"#,##0.00", loadedSheet.cell("D1").style().numberFormat());
        assertEquals("yyyy-mm-dd", loadedSheet.cell("E1").style().numberFormat());
        assertEquals("hh:mm:ss", loadedSheet.cell("F1").style().numberFormat());
        assertEquals("yyyy-mm-dd hh:mm:ss", loadedSheet.cell("G1").style().numberFormat());
        assertEquals("SUM(B1:B1)", loadedSheet.cell("H1").formula().orElseThrow());

        try (ZipFile zipFile = new ZipFile(output.toFile())) {
            String worksheet = new String(
                    zipFile.getInputStream(zipFile.getEntry("xl/worksheets/sheet1.xml")).readAllBytes());
            assertTrue(worksheet.contains("<col min=\"1\" max=\"1\" width=\"18\" customWidth=\"1\"/>"));
            assertTrue(worksheet.contains("<col min=\"2\" max=\"2\" width=\"12\" customWidth=\"1\"/>"));
            assertTrue(worksheet.contains("<row r=\"1\" ht=\"24\" customHeight=\"1\">"));
        }
    }

    @Test
    void rowWithoutArgumentsShouldAppendNextRow() throws Exception {
        ExcelWorkbook workbook = KyraExcel.create();
        ExcelSheet sheet = workbook.sheet("Sheet1");

        sheet.row().cell(Cell.text("header"));
        sheet.row().cell(Cell.text("first"));
        sheet.row().cell(Cell.text("second"));

        Path output = tempDir.resolve("append-row.xlsx");
        workbook.save(output);

        ExcelWorkbook loaded = KyraExcel.open(output);
        ExcelSheet loadedSheet = loaded.sheet("Sheet1");
        assertEquals("header", loadedSheet.cell("A1").value());
        assertEquals("first", loadedSheet.cell("A2").value());
        assertEquals("second", loadedSheet.cell("A3").value());
    }

    @Test
    void shouldReportRowsCreatedByExplicitRowAccess() {
        ExcelWorkbook workbook = KyraExcel.create();
        ExcelSheet sheet = workbook.sheet("Sheet1");

        assertTrue(!sheet.hasRow(4));
        sheet.row(4);
        assertTrue(sheet.hasRow(4));

        assertTrue(!sheet.hasRow("C10"));
        sheet.row("C10");
        assertTrue(sheet.hasRow("A10"));
    }

    @Test
    void rowWithoutArgumentsShouldAppendAfterLoadedRows() throws Exception {
        ExcelWorkbook workbook = KyraExcel.create();
        ExcelSheet sheet = workbook.sheet("Sheet1");
        sheet.row().cell(Cell.text("header"));
        sheet.row().cell(Cell.text("first"));

        Path output = tempDir.resolve("append-loaded-row.xlsx");
        workbook.save(output);

        ExcelWorkbook loaded = KyraExcel.open(output);
        ExcelSheet loadedSheet = loaded.sheet("Sheet1");
        assertTrue(loadedSheet.hasRow(0));
        assertTrue(loadedSheet.hasRow(1));
        assertTrue(!loadedSheet.hasRow(2));

        SheetRow firstRow = loadedSheet.row(0);
        SheetRow secondRow = loadedSheet.row("A2");
        assertEquals(1, firstRow.row());
        assertEquals(2, secondRow.row());
        assertTrue(firstRow.hasCell(0));
        assertTrue(firstRow.hasCell("A"));
        assertEquals("header", firstRow.value(0));
        assertEquals("header", firstRow.value("A"));
        assertEquals("first", secondRow.cell(0).value());
        SheetRow createdRow = loadedSheet.row();
        assertEquals(3, createdRow.row());
        assertTrue(loadedSheet.hasRow(2));

        createdRow.cell(Cell.text("second"));
        assertEquals("header", loadedSheet.cell("A1").value());
        assertEquals("first", loadedSheet.cell("A2").value());
        assertEquals("second", loadedSheet.cell("A3").value());
    }

    @Test
    void shouldAppendAfterSparseRowsAndUseIndependentColumnAndRowBounds() throws Exception {
        var book = KyraExcel.create();
        var sheet = book.sheet("Report");
        sheet.row(0).cell(Cell.text("header"));
        assertEquals(2, sheet.row().row());
        sheet.value("Z1", "right").value("A9", "bottom");
        sheet.row(3);
        var path = tempDir.resolve("sparse.xlsx");
        book.save(path);
        assertTrue(worksheetXml(path).contains("<dimension ref=\"A1:Z9\"/>"));
        var loaded = KyraExcel.open(path).sheet("Report");
        loaded.row().cell(Cell.text("new"));
        assertEquals("header", loaded.cell("A1").value());
        assertEquals("right", loaded.cell("Z1").value());
        assertEquals("bottom", loaded.cell("A9").value());
        assertEquals("new", loaded.cell("A10").value());
        loaded.row("C50");
        assertEquals(51, loaded.row().row());
        loaded.merge("A52:B55");
        assertEquals(56, loaded.row().row());
        loaded.value("A1048576", "last");
        assertThrows(IllegalArgumentException.class, loaded::row);
        assertEquals("last", loaded.cell("A1048576").value());
    }

    @Test
    void shouldRoundTripStyledBlanksColumnWidthsAndEmptyRows() throws Exception {
        var book = KyraExcel.create();
        var sheet = book.sheet("Report");
        var style = CellStyle.builder().fillColor("#1256AA").numberFormat("[h]:mm:ss").build();
        sheet.width("C", 32.5).height(0, 28).value("A1", "header");
        sheet.cell("H4").style(style);
        sheet.height(7, 19.5);
        sheet.row(9);
        var original = tempDir.resolve("sizes.xlsx");
        book.save(original);
        var reopened = KyraExcel.open(original);
        var saved = tempDir.resolve("resaved.xlsx");
        reopened.save(saved);
        String xml = worksheetXml(saved);
        assertTrue(xml.contains("<dimension ref=\"A1:H4\"/>"));
        assertTrue(xml.contains("min=\"3\" max=\"3\" width=\"32.5\""));
        assertTrue(xml.contains("<row r=\"1\" ht=\"28\""));
        assertTrue(xml.contains("<row r=\"8\" ht=\"19.5\""));
        var loaded = KyraExcel.open(saved).sheet("Report");
        var blank = loaded.findCell("H4").orElseThrow();
        assertNull(blank.value());
        assertEquals(style, blank.style());
        assertTrue(loaded.hasRow(9));
        assertEquals(11, loaded.row().row());
    }

    @Test
    void styleIdsAreStableForEquivalentStylesAndDistinctFontsAndFills() throws Exception {
        var registry = new StyleRegistry();
        assertEquals(0, registry.indexOf(CellStyle.builder().build()));
        var book = KyraExcel.create();
        var sheet = book.sheet("Report");
        for (int i = 1; i <= 512; i++) {
            var style = CellStyle.builder().fillColor(String.format("#%06X", i))
                    .font(FontStyle.builder().name("Font" + i).build()).numberFormat("0.00E+00").build();
            assertEquals(i, registry.indexOf(style));
            assertEquals(i, registry.indexOf(style.toBuilder().build()));
            sheet.cell(i, 1).style(style);
        }
        assertEquals(513, registry.styles().size());
        var path = tempDir.resolve("styles.xlsx");
        book.save(path);
        var loaded = KyraExcel.open(path).sheet("Report");
        for (int i : List.of(1, 256, 512)) {
            assertEquals(registry.get(i), loaded.cell(i, 1).style());
        }
    }

    @Test
    void invalidSheetNamesDoNotCloseTheActiveStreamingSheet() throws Exception {
        var output = new ByteArrayOutputStream();
        try (var book = KyraExcel.stream(output)) {
            var first = book.sheet("Sales");
            var pending = first.row().cell(Cell.text("a"));
            assertThrows(IllegalArgumentException.class, () -> book.sheet(" sales "));
            assertThrows(IllegalArgumentException.class, () -> book.sheet("bad/name"));
            pending.cell(Cell.text("b"));
            first.row(Cell.text("c"));
            book.sheet("Next").row(Cell.text("d"));
            assertThrows(IllegalStateException.class, first::row);
        }
        var book = KyraExcel.read(new ByteArrayInputStream(output.toByteArray()));
        assertEquals(2, book.sheets().size());
        assertEquals("b", book.sheet("Sales").cell("B1").value());
        assertEquals("c", book.sheet("Sales").cell("A2").value());
        assertEquals("d", book.sheet("Next").cell("A1").value());
    }

    @Test
    void shouldWriteLargeWorkbookOneRowAtATime() throws Exception {
        Path output = tempDir.resolve("streaming.xlsx");
        StreamingSheetRow firstRow;
        try (StreamingExcelWorkbook workbook = KyraExcel.stream(output)) {
            StreamingExcelSheet sheet = workbook.sheet("Report")
                    .width("A", 12)
                    .width("B", 24);
            firstRow = sheet.row()
                    .height(24)
                    .cell(
                            Cell.text("Id").style(Style.bold()),
                            Cell.text("Name").style(Style.bold())
                    );
            for (int i = 1; i <= 10_000; i++) {
                sheet.row(Cell.number(i), Cell.text("row-" + i));
            }
            sheet.merge("A10002:B10002");
            sheet.row().cell(Cell.text("Finished"));

            assertThrows(IllegalStateException.class, () -> firstRow.cell(Cell.text("late")));
        }

        ExcelWorkbook loaded = KyraExcel.open(output);
        ExcelSheet sheet = loaded.sheet("Report");
        assertEquals("Id", sheet.cell("A1").value());
        assertEquals(1, ((Number) sheet.cell("A2").value()).intValue());
        assertEquals("row-10000", sheet.cell("B10001").value());
        assertEquals("Finished", sheet.cell("A10002").value());
        assertEquals("A10002:B10002", sheet.mergedRegions().getFirst().reference());
        assertTrue(sheet.cell("A1").style().font().bold());
    }

    @Test
    void shouldWriteMultipleStreamingSheets() throws Exception {
        Path output = tempDir.resolve("streaming-sheets.xlsx");
        try (StreamingExcelWorkbook workbook = KyraExcel.stream(output)) {
            workbook.sheet("First").row(Cell.text("one"));
            StreamingExcelSheet second = workbook.sheet("Second");
            second.row().skip().cell(Cell.formula("=1+1", 2));
        }

        ExcelWorkbook loaded = KyraExcel.open(output);
        assertEquals(2, loaded.sheets().size());
        assertEquals("one", loaded.sheet("First").cell("A1").value());
        assertEquals("1+1", loaded.sheet("Second").cell("B1").formula().orElseThrow());
        assertEquals(2, ((Number) loaded.sheet("Second").cell("B1").value()).intValue());
    }

    @Test
    void shouldKeepMergedRegionsUniqueOrderedAndLiveAcrossUnmergeAndSave() throws Exception {
        ExcelWorkbook workbook = KyraExcel.create();
        ExcelSheet sheet = workbook.sheet("Sales");
        List<CellRange> live = sheet.mergedRegions();
        sheet.merge("A1:B1").merge("D2:E3").merge("B1:A1");
        assertEquals(List.of(CellRange.parse("A1:B1"), CellRange.parse("D2:E3")), live);
        assertThrows(UnsupportedOperationException.class, live::clear);
        sheet.unmerge("B1:A1").merge("A1:B1");
        assertEquals(List.of(CellRange.parse("D2:E3"), CellRange.parse("A1:B1")), live);
        sheet.value("D2", "keep").value("E3", "hide").value("F3", "outside");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        workbook.write(output);
        var loaded = KyraExcel.read(new ByteArrayInputStream(output.toByteArray())).sheet("Sales");
        assertEquals(live, loaded.mergedRegions());
        assertEquals("keep", loaded.cell("D2").value());
        assertNull(loaded.cell("E3").value());
        assertEquals("outside", loaded.cell("F3").value());
        sheet.unmerge("D2:E3");
        output.reset();
        workbook.write(output);
        assertEquals("hide", KyraExcel.read(new ByteArrayInputStream(output.toByteArray()))
                .sheet("Sales").cell("E3").value());
    }

    @Test
    void shouldPreserveUnicodeAcrossStreamingBuffersAndDiscardOversizedRows() throws Exception {
        var output = new ByteArrayOutputStream();
        String text = "汉字\uD83D\uDE80".repeat(7000);
        try (var workbook = KyraExcel.stream(output)) {
            var sheet = workbook.sheet("Sales");
            sheet.merge("D3:E3").merge("A3:B3").merge("E3:D3");
            sheet.row(Cell.text(text), Cell.text(text), Cell.text(text), Cell.text(text), Cell.text(text));
            sheet.row(Cell.text("含有 <&> 和 ' 引号"));
            sheet.row(Cell.text("end"));
            workbook.sheet("Next").row(Cell.text("next"));
        }
        var book = KyraExcel.read(new ByteArrayInputStream(output.toByteArray()));
        var sheet = book.sheet("Sales");
        assertEquals(text, sheet.cell("A1").value());
        assertEquals(text, sheet.cell("E1").value());
        assertEquals("含有 <&> 和 ' 引号", sheet.cell("A2").value());
        assertEquals("end", sheet.cell("A3").value());
        assertEquals(List.of(CellRange.parse("D3:E3"), CellRange.parse("A3:B3")), sheet.mergedRegions());
        assertEquals("next", book.sheet("Next").cell("A1").value());
    }

    @Test
    void shouldBatchStreamingWritesToTheUnderlyingOutput() throws Exception {
        CountingOutputStream output = new CountingOutputStream();
        try (StreamingExcelWorkbook workbook = KyraExcel.stream(output)) {
            StreamingExcelSheet sheet = workbook.sheet("Report");
            for (int i = 0; i < 10_000; i++) {
                sheet.row(
                        Cell.number(i),
                        Cell.text("row-" + i + "-abcdefghijklmnopqrstuvwxyz")
                );
            }
        }

        assertTrue(output.writeCalls < 100);
        ExcelWorkbook loaded = KyraExcel.read(new ByteArrayInputStream(output.bytes()));
        assertEquals("row-9999-abcdefghijklmnopqrstuvwxyz", loaded.sheet("Report").cell("B10000").value());
    }

    private static final class CountingOutputStream extends OutputStream {
        private final ByteArrayOutputStream delegate = new ByteArrayOutputStream();
        private int writeCalls;

        @Override
        public void write(int value) {
            writeCalls++;
            delegate.write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            writeCalls++;
            delegate.write(bytes, offset, length);
        }

        byte[] bytes() {
            return delegate.toByteArray();
        }
    }
}

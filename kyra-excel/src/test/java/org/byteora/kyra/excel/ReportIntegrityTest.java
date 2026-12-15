package org.byteora.kyra.excel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.AbstractList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.DoubleAdder;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReportIntegrityTest {
    private static ExcelWorkbook roundTrip(ExcelWorkbook workbook) throws IOException {
        var bytes = new ByteArrayOutputStream();
        workbook.write(bytes);
        return KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray()));
    }

    @Test
    void overlappingMergesFailBeforeChangingRowsOrCoveringValues() throws IOException {
        var book = KyraExcel.create();
        var sheet = book.sheet("Report").value("E3", 42).merge("B2:D4").merge("D4:B2");
        for (String conflict : List.of("D3:F6", "A3:E3", "C3:D3", "A1:E5", "D4:E1048576")) {
            assertThrows(IllegalArgumentException.class, () -> sheet.merge(conflict), conflict);
        }
        assertEquals(List.of(CellRange.parse("B2:D4")), sheet.mergedRegions());
        assertFalse(sheet.hasRow("E1048576"));
        sheet.merge("E3:F3").merge("B5:D5");
        assertEquals(42L, roundTrip(book).sheet("Report").cell("E3").value());
        sheet.unmerge("B2:D4").merge("A3:D3");
        assertThrows(IllegalArgumentException.class, () -> sheet.merge("D3:E3"));
    }

    @Test
    void verticalMergeChecksEarlierWiderRangesInTheSameColumn() {
        var sheet = KyraExcel.create().sheet("Report");
        var regions = sheet.mergedRegions();
        sheet.merge("A5:B6").merge("A1:F2").merge("A3:C4");
        assertThrows(IllegalArgumentException.class, () -> sheet.merge("F2:F6"));
        sheet.unmerge("A1:F2").merge("F2:F6");
        assertEquals(List.of(CellRange.parse("A5:B6"), CellRange.parse("A3:C4"), CellRange.parse("F2:F6")), regions);
    }

    @Test
    void rejectedStreamingMergeLeavesThePendingRowAndLaterMergesIntact() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var stream = KyraExcel.stream(bytes)) {
            var sheet = stream.sheet("Report").merge("C1:D2");
            var pending = sheet.row().cell(Cell.number(7));
            assertThrows(IllegalArgumentException.class, () -> sheet.merge("A1:C1"));
            pending.cell(Cell.number(8));
            sheet.merge("D2:C1").merge("A2:B2");
        }
        var saved = KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray())).sheet("Report");
        assertEquals(8L, saved.cell("B1").value());
        assertEquals(List.of(CellRange.parse("C1:D2"), CellRange.parse("A2:B2")), saved.mergedRegions());
    }

    @Test
    void runningSumsVisitInputsLinearlyAcrossInterleavedColumns() {
        var sheet = KyraExcel.create().sheet("Totals");
        int rows = 1000;
        for (int i = 1; i <= rows; i++) {
            sheet.value(i, 1, i).value(i, 2, 1)
                    .formula("C" + i, "SUM($A$1:A" + i + ")")
                    .formula("D" + i, "SUM(A$1:$B" + i + ")");
        }
        var sorted = List.copyOf(sheet.cells());
        var counted = new AbstractList<ExcelCell>() {
            int reads;
            @Override public int size() { return sorted.size(); }
            @Override public ExcelCell get(int i) { reads++; return sorted.get(i); }
        };
        var cache = new FormulaCache(counted, List.of());
        for (int i = 1; i <= rows; i++) {
            for (int col = 3; col <= 4; col++) {
                var cell = sheet.cell(i, col);
                var expected = BigDecimal.valueOf(i * (i + 1L) / 2 + (col == 4 ? i : 0));
                assertEquals(expected, cache.evaluate(cell, cell.formula().orElseThrow(), 0));
            }
        }
        assertTrue(counted.reads < 4 * counted.size(), () -> "Cell visits: " + counted.reads);
    }

    @Test
    void sumReuseRequiresAnExactPrefixAndNeverStoresPartialResults() throws IOException {
        var book = KyraExcel.create();
        var sheet = book.sheet("Totals").value("A1", 2).value("A2", 4).value("B2", 8).value("A4", 16);
        sheet.formula("C1", "SUM(A1:B2)").formula("C2", "SUM(A1:A2)")
                .formula("C3", "SUM(A2:A4)").formula("C4", "SUM(A2:A2)")
                .formula("A5", "B2*3").formula("C5", "SUM(A2:A5)").formula("C6", "SUM(A2:A6)")
                .formula("C7", "SUM(A2:A4)").formula("C8", "SUM(C1:C4)");
        var saved = roundTrip(book).sheet("Totals");
        assertEquals(14L, saved.cell("C1").value());
        assertEquals(6L, saved.cell("C2").value());
        assertEquals(20L, saved.cell("C3").value());
        assertEquals(4L, saved.cell("C4").value());
        assertNull(saved.cell("C5").value());
        assertNull(saved.cell("C6").value());
        assertEquals(20L, saved.cell("C7").value());
        assertEquals(44L, saved.cell("C8").value());
    }

    @Test
    void invalidDollarPositionsDoNotCreateFalseSumCaches() throws IOException {
        var book = KyraExcel.create();
        var sheet = book.sheet("Report").value("A1", 11).value("A11", 15);
        sheet.formula("B1", "SUM(A1$)").formula("B2", "SUM(A1$1)")
                .formula("B3", "SUM($$A1:A11)").formula("B4", "SUM($A1:A$11)");
        var saved = roundTrip(book).sheet("Report");
        assertNull(saved.cell("B1").value());
        assertNull(saved.cell("B2").value());
        assertNull(saved.cell("B3").value());
        assertEquals(26L, saved.cell("B4").value());
    }

    @Test
    void directStyleConstructorsMatchBuildersAndRoundTripFormatText() throws IOException {
        var font = new FontStyle(null, 11, false, false, false, "#abc123");
        assertEquals(FontStyle.builder().color("abc123").build(), font);
        String format = "0.00\"_x0041_\tline\nbreak\"";
        var style = new CellStyle(null, format, "aabbcc", " ", null, false);
        assertEquals(CellStyle.builder().numberFormat(format).fillColor("#aabbcc").build(), style);
        assertThrows(IllegalArgumentException.class, () -> new FontStyle("Test", 12, false, false, false, "oops"));
        assertThrows(IllegalArgumentException.class, () -> new CellStyle(null, null, "bogus", null, null, false));
        var book = KyraExcel.create();
        book.sheet("Data").cell("A1").value(42).style(style);
        assertEquals(style, roundTrip(book).sheet("Data").cell("A1").style());
    }

    @Test
    void snapshotsMutableNumbersAndRejectsInvalidNumericTextBeforeWriting() throws IOException {
        var book = KyraExcel.create();
        var sheet = book.sheet("Data");
        var amount = new AtomicLong(42);
        var bytes = new ByteArrayOutputStream();
        try (var stream = KyraExcel.stream(bytes)) {
            sheet.value("A1", amount).formula("B1", "SUM(A1)");
            stream.sheet("Data").row(Cell.number(amount), Cell.formula("A1", amount));
            amount.set(99);
        }
        for (var saved : List.of(roundTrip(book), KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray())))) {
            assertEquals(42L, saved.sheet("Data").cell("A1").value());
            assertEquals(42L, saved.sheet("Data").cell("B1").value());
        }
        var invalid = new DoubleAdder();
        invalid.add(Double.NaN);
        assertThrows(IllegalArgumentException.class, () -> Cell.number(invalid));
        assertThrows(IllegalArgumentException.class, () -> Cell.formula("1", invalid));
        assertThrows(IllegalArgumentException.class, () -> sheet.value("A99", invalid));
        assertEquals(2, sheet.row().row());
    }

    @Test
    void invalidReferencesDoNotOverwriteA1OrCreateFalseSumCaches() throws IOException {
        var book = KyraExcel.create();
        var sheet = book.sheet("Report").value("A1", 11);
        for (String invalid : List.of("A+1", "MWLQKWW1", "ß1", "A１")) {
            assertThrows(IllegalArgumentException.class, () -> sheet.value(invalid, 42), invalid);
        }
        assertThrows(IllegalArgumentException.class, () -> sheet.width("MWLQKWW", 12));
        sheet.formula("B1", "SUM(A+1)").formula("C1", " = SUM($A$1) ");
        var data = roundTrip(book).sheet("Report");
        assertEquals(11L, data.cell("A1").value());
        assertNull(data.cell("B1").value());
        assertEquals(11L, data.cell("C1").value());
    }

    @Test
    void formulaStringLiteralsPreserveCarriageReturnsInBothWriters() throws IOException {
        String formula = "\"first\rsecond\r\nthird\n_x0041_ & 😀\"";
        var book = KyraExcel.create();
        book.sheet("Data").formula("A1", formula);
        var bytes = new ByteArrayOutputStream();
        try (var stream = KyraExcel.stream(bytes)) {
            stream.sheet("Data").row(Cell.formula(formula));
        }
        for (var saved : List.of(roundTrip(book), KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray())))) {
            assertEquals(formula, saved.sheet("Data").cell("A1").formula().orElseThrow());
        }
    }

    @Test
    void invalidXmlInFormulasIsRejectedBeforeMutatingTheSheet() {
        var sheet = KyraExcel.create().sheet("Data").value("A1", 42);
        for (String invalid : List.of("\"a\0b\"", "\"\uFFFE\"", "\"\uD800\"", "\"\uDC00\"")) {
            assertThrows(IllegalArgumentException.class, () -> Cell.formula(invalid));
            assertThrows(IllegalArgumentException.class, () -> sheet.formula("B40", invalid));
            assertThrows(IllegalArgumentException.class, () -> sheet.cell("A1").formula(invalid));
        }
        assertEquals(42, sheet.cell("A1").value());
        assertTrue(sheet.cell("A1").formula().isEmpty());
        assertEquals(2, sheet.row().row());
    }

    @Test
    void rejectedInputsDoNotAdvanceAppendPositionOrFlushThePendingRow() throws IOException {
        var data = KyraExcel.create().sheet("Data");
        assertThrows(IllegalArgumentException.class, () -> data.value("A1048576", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> data.value(300, 1, Float.NEGATIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> data.formula("B40", " = "));
        assertTrue(data.cells().isEmpty());
        assertEquals(1, data.row().row());

        var bytes = new ByteArrayOutputStream();
        try (var stream = KyraExcel.stream(bytes)) {
            var sheet = stream.sheet("Data");
            var pending = sheet.row().cell(Cell.text("first"));
            assertThrows(IllegalArgumentException.class, () -> sheet.row(new Cell[CellRef.MAX_COLUMN + 1]));
            assertThrows(NullPointerException.class, () -> sheet.row((Cell[]) null));
            pending.cell(Cell.text("second"));
            assertEquals(2, sheet.row().row());
        }
        var saved = KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray())).sheet("Data");
        assertEquals("second", saved.cell("B1").value());
        assertEquals(3, saved.row().row());
    }

    @Test
    void rowBoundsAreCheckedBeforeChangingCellsOrCursors() throws IOException {
        var sheet = KyraExcel.create().sheet("Report");
        var row = sheet.row();
        assertThrows(IllegalArgumentException.class, () -> row.skip(Integer.MAX_VALUE));
        row.cell(Cell.number(1)).skip(CellRef.MAX_COLUMN - 2);
        assertThrows(IllegalArgumentException.class, () -> row.cell(Cell.number(2), Cell.number(3)));
        assertTrue(sheet.findCell("XFD1").isEmpty());
        row.cell(Cell.number(4));
        assertEquals(1, sheet.cell("A1").value());
        assertEquals(4, sheet.cell("XFD1").value());

        var bytes = new ByteArrayOutputStream();
        try (var book = KyraExcel.stream(bytes)) {
            var streaming = book.sheet("Report").row().skip(CellRef.MAX_COLUMN - 1);
            assertThrows(IllegalArgumentException.class, () -> streaming.cell(Cell.number(2), Cell.number(3)));
            streaming.cell(Cell.number(4));
        }
        var saved = KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray())).sheet("Report");
        assertEquals(4L, saved.cell("XFD1").value());
    }

    @Test
    void streamingRowsCaptureCellStyleWhenAppended() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var book = KyraExcel.stream(bytes)) {
            var row = book.sheet("Report").row();
            var cell = Cell.number(123);
            row.cell(cell);
            row.cell(cell.numberFormat("0.00"));
            cell.numberFormat("0%");
        }
        var data = KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray())).sheet("Report");
        assertNull(data.cell("A1").style().numberFormat());
        assertEquals("0.00", data.cell("B1").style().numberFormat());
    }

    @Test
    void rejectsEmptyFormulasAndInvalidSheetNamesBeforeWriting() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> Cell.formula(" = "));
        assertThrows(IllegalArgumentException.class, () -> Cell.formula(" ", 42));
        try (var stream = KyraExcel.stream(new ByteArrayOutputStream())) {
            for (String name : List.of("'Sales", "Sales'", "bad\uFFFF", "bad\uD800")) {
                assertThrows(IllegalArgumentException.class, () -> stream.sheet(name));
                assertThrows(IllegalArgumentException.class, () -> KyraExcel.create().sheet(name));
            }
            stream.sheet("O'Brien 🚀").row(Cell.number(42));
        }
    }

    @Test
    void recalculatesDependentSumsWhenEditingAnExistingReport() throws IOException {
        var book = KyraExcel.create();
        book.sheet("Sales").value("A1", 1).value("A2", 2)
                .formula("A3", "SUM(A1:A2)").formula("A4", "SUM(A1:A3)")
                .formula("B1", "SUM(A3:A4)");
        var imported = roundTrip(book);
        assertEquals(6L, imported.sheet("Sales").cell("A4").value());
        assertEquals(9L, imported.sheet("Sales").cell("B1").value());
        imported.sheet("Sales").value("A2", 10);
        var saved = roundTrip(imported).sheet("Sales");
        assertEquals(11L, saved.cell("A3").value());
        assertEquals(22L, saved.cell("A4").value());
        assertEquals(33L, saved.cell("B1").value());
    }

    @Test
    void respectsExplicitCachesAndAvoidsPartialSumsForCyclesAndUnknownFormulas() throws IOException {
        var book = KyraExcel.create();
        var sheet = book.sheet("Totals");
        sheet.row().cell(Cell.number(42), Cell.formula("SUM(A1)", 7), Cell.formula("SUM(B1)"));
        sheet.formula("D1", "SUM(E1)").formula("E1", "SUM(D1)");
        sheet.formula("F1", "A1*2").formula("G1", "SUM(A1:F1)");
        sheet.formula("H1", "SUM(A2:B1048576)");
        var saved = roundTrip(book).sheet("Totals");
        assertEquals(7L, saved.cell("C1").value());
        assertNull(saved.cell("D1").value());
        assertNull(saved.cell("E1").value());
        assertNull(saved.cell("G1").value());
        assertEquals(0L, saved.cell("H1").value());
    }

    @Test
    void specialTextRoundTripsThroughBothWriters() throws IOException {
        var text = " \0\u0001\b\t\r\n\r<&>\"' _x0001_ _x005F_ _x000D_ 中文😀\uFFFE "
                + "_x0041\u0001 _x00ff\0 _x0042\uFFFE _xABCD😀 _x0043\t _x0044_x0045_ ";
        var book = KyraExcel.create();
        book.sheet("Report").value("A1", text);
        assertEquals(text, roundTrip(book).sheet("Report").cell("A1").value());
        var bytes = new ByteArrayOutputStream();
        try (var stream = KyraExcel.stream(bytes)) {
            stream.sheet("Report").row(Cell.text(text));
        }
        var copy = KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(text, copy.sheet("Report").cell("A1").value());
        assertEquals("\u0001_x0001_", XmlSupport.decodeCellText("_x0001__x005F_x0001_"));
    }

    @Test
    void normalizedLookupsReuseTheSheetAndKeepTheOriginalName() throws IOException {
        var book = KyraExcel.create();
        var report = book.sheet(" Report ");
        assertSame(report, book.sheet("Report"));
        assertSame(report, book.sheet("report"));
        assertEquals(List.of("Report"), roundTrip(book).sheets().stream().map(ExcelSheet::name).toList());
    }

    @Test
    void rejectsNonFiniteNumbersBeforeAddingThemToAReport() throws IOException {
        var sheet = KyraExcel.create().sheet("Report");
        for (Number number : List.of(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException.class, () -> sheet.value("A1", number));
            assertThrows(IllegalArgumentException.class, () -> Cell.number(number));
            assertThrows(IllegalArgumentException.class, () -> Cell.formula("1+1", number));
            assertThrows(IllegalArgumentException.class, () -> sheet.width(0, number.doubleValue()));
            assertThrows(IllegalArgumentException.class, () -> sheet.height(0, number.doubleValue()));
        }
        assertDoesNotThrow(() -> Cell.number(BigDecimal.TEN.pow(400)));
        try (var book = KyraExcel.stream(new ByteArrayOutputStream())) {
            var report = book.sheet("Report");
            assertThrows(IllegalArgumentException.class, () -> report.width(0, Double.NaN));
            var row = report.row();
            assertThrows(IllegalArgumentException.class, () -> row.height(Double.POSITIVE_INFINITY));
        }
    }
}

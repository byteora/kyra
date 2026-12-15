package org.byteora.kyra.excel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.LocalTime;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkbookEditTest {
    @Test
    void unmergeReleasesOnlyRowsUsedExclusivelyByRemovedRange() throws IOException {
        var book = KyraExcel.create();
        var sheet = book.sheet("Data").value("A2", 12).merge("A1:B1048576").merge("C3:D7");
        sheet.row("A4");
        sheet.height("A5", 20);
        sheet.unmerge("A1:B1048576");
        assertFalse(sheet.hasRow("A1048576"));
        assertTrue(sheet.hasRow("A7"));
        sheet.unmerge("C3:D7");
        assertTrue(sheet.hasRow("A4"));
        assertFalse(sheet.hasRow("A7"));
        assertEquals(6, sheet.row().row());
        var reopened = reopen(book, NumberReadMode.DEFAULT).sheet("Data");
        assertEquals(12L, reopened.cell("A2").value());
        assertEquals(20D, reopened.rowHeights().get(5));
        assertEquals(7, reopened.row().row());
    }

    @Test
    void creatingASheetInvalidatesSheetCountButLookingUpAnExistingSheetDoesNot() throws IOException {
        var book = KyraExcel.create();
        book.sheet("Data").row().cell(Cell.formula("SHEETS()", 1));
        var imported = reopen(book, NumberReadMode.DEFAULT);
        imported.sheet("data");
        assertEquals(1L, reopen(imported, NumberReadMode.DEFAULT).sheet("Data").cell("A1").value());
        imported.sheet("Empty");
        assertNull(reopen(imported, NumberReadMode.DEFAULT).sheet("Data").cell("A1").value());
    }

    private static ExcelWorkbook reopen(ExcelWorkbook book, NumberReadMode mode) throws IOException {
        var output = new ByteArrayOutputStream();
        book.write(output);
        return KyraExcel.read(new ByteArrayInputStream(output.toByteArray()), mode);
    }

    @Test
    void defaultReadsKeepExactNumbersForSavingAndRecalculationUntilReplaced() throws IOException {
        var large = new BigInteger("9223372036854775808");
        var amount = new BigDecimal("9007199254740993.012300");
        var book = KyraExcel.create();
        book.sheet("Data").value("A1", large).value("A2", 2).formula("A3", "SUM(A1:A2)")
                .value("B1", amount).value("B2", large.toString()).formula("B3", "SUM(B1:B2)");
        var imported = reopen(book, NumberReadMode.DEFAULT);
        var data = imported.sheet("Data");
        assertEquals(large.toString(), data.cell("A1").value());
        assertEquals(amount.doubleValue(), data.cell("B1").value());
        assertEquals(2L, data.cell("A2").value());

        data.value("C1", "unrelated");
        var saved = reopen(imported, NumberReadMode.EXACT).sheet("Data");
        assertEquals(large, saved.cell("A1").value());
        assertEquals(large.add(BigInteger.TWO), saved.cell("A3").value());
        assertEquals(amount, saved.cell("B1").value());
        assertEquals(large.toString(), saved.cell("B2").value());
        assertEquals(amount, saved.cell("B3").value());

        data.value("A1", large.toString()).value("B1", 5);
        var edited = reopen(imported, NumberReadMode.DEFAULT).sheet("Data");
        assertEquals(2L, edited.cell("A3").value());
        assertEquals(5L, edited.cell("B3").value());
    }

    @Test
    void preservesImportedNumericCachesUntilTheFormulaChanges() throws IOException {
        var large = new BigInteger("9223372036854775808");
        var book = KyraExcel.create();
        book.sheet("Data").row().cell(Cell.formula("2^63", large), Cell.number(2), Cell.number(1e20));
        var imported = reopen(book, NumberReadMode.DEFAULT);
        var formula = imported.sheet("Data").cell("A1");
        assertEquals(large.toString(), formula.value());
        var saved = reopen(imported, NumberReadMode.EXACT).sheet("Data");
        assertEquals(large, saved.cell("A1").value());
        assertEquals(new BigDecimal("1.0E20"), saved.cell("C1").value());
        formula.formula("SUM(B1)");
        imported.sheet("Data").formula("C1", "SUM(A1:B1)");
        var edited = reopen(imported, NumberReadMode.DEFAULT).sheet("Data");
        assertEquals(2L, edited.cell("A1").value());
        assertEquals(4L, edited.cell("C1").value());
    }

    @Test
    void editsInvalidateImportedCachesAcrossSheetsButKeepExplicitResults() throws IOException {
        var book = KyraExcel.create();
        book.sheet("Report").row().cell(Cell.formula("Sales!A1*2", 6), Cell.formula("SUM(A1)"));
        book.sheet("Sales").value("A1", 3).formula("B1", "SUM(A1)");
        var imported = reopen(book, NumberReadMode.DEFAULT);
        var sales = imported.sheet("Sales");
        sales.cell("A1").numberFormat("0.00");
        assertEquals(6L, reopen(imported, NumberReadMode.DEFAULT).sheet("Report").cell("A1").value());

        sales.value("A1", 5);
        var edited = reopen(imported, NumberReadMode.DEFAULT);
        assertEquals(5L, edited.sheet("Sales").cell("B1").value());
        var report = edited.sheet("Report");
        assertEquals("Sales!A1*2", report.cell("A1").formula().orElseThrow());
        assertNull(report.cell("A1").value());
        assertNull(report.cell("B1").value());

        imported.sheet("Report").cell("A1").value(10);
        var refreshed = reopen(imported, NumberReadMode.DEFAULT).sheet("Report");
        assertEquals(10L, refreshed.cell("A1").value());
        assertEquals(10L, refreshed.cell("B1").value());
    }

    @Test
    void mergingImportedDataRecalculatesSumsWithoutTheHiddenValue() throws IOException {
        var book = KyraExcel.create();
        book.sheet("Data").value("A1", 1).value("A2", 2).formula("A3", "SUM(A1:A2)");
        var imported = reopen(book, NumberReadMode.DEFAULT);
        assertEquals(3L, imported.sheet("Data").cell("A3").value());
        imported.sheet("Data").merge("A1:A2");
        var merged = reopen(imported, NumberReadMode.DEFAULT).sheet("Data");
        assertNull(merged.cell("A2").value());
        assertEquals(1L, merged.cell("A3").value());
    }

    @Test
    void onlyChangingImportedMergesInvalidatesFormulaCaches() throws IOException {
        var book = KyraExcel.create();
        book.sheet("Data").merge("A1:A2").row("A1").cell(Cell.number(1), Cell.formula("A1*2", 2));
        var imported = reopen(book, NumberReadMode.DEFAULT);
        var data = imported.sheet("Data");
        data.merge("A1:A2").unmerge("C1:C2");
        assertEquals(2L, reopen(imported, NumberReadMode.DEFAULT).sheet("Data").cell("B1").value());
        data.unmerge("A1:A2");
        assertNull(reopen(imported, NumberReadMode.DEFAULT).sheet("Data").cell("B1").value());
    }

    @Test
    void skipsTheFictitiousExcelLeapDayForDatesAndDateTimes() throws IOException {
        var book = KyraExcel.create();
        var sheet = book.sheet("Dates");
        for (var date : new LocalDate[]{
                LocalDate.of(1900, 1, 1), LocalDate.of(1900, 2, 28), LocalDate.of(1900, 3, 1)}) {
            sheet.row().cell(Cell.date(date), Cell.datetime(date.atStartOfDay()),
                    Cell.datetime(date.atTime(LocalTime.NOON)));
        }
        var saved = reopen(book, NumberReadMode.DEFAULT).sheet("Dates");
        int row = 1;
        for (long serial : new long[]{1, 59, 61}) {
            assertEquals(serial, saved.cell(row, 1).value());
            assertEquals(serial, saved.cell(row, 2).value());
            assertEquals(serial + 0.5, saved.cell(row, 3).value());
            row++;
        }
    }
}

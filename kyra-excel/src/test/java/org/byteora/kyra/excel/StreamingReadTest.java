package org.byteora.kyra.excel;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class StreamingReadTest {
    @Test
    void fileAndStreamReadersStopEarlyAndMatchTheWorkbookValues() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var book = KyraExcel.stream(bytes)) {
            var first = book.sheet("First");
            first.row(Cell.text("a"), Cell.number(1), Cell.formula("B1*2", 2));
            first.row(Cell.text("b"), Cell.number(3));
            book.sheet("Second").row(Cell.text("only"));
        }
        var file = Files.createTempFile("kyra-rows-", ".xlsx");
        try {
            Files.write(file, bytes.toByteArray());
            assertEquals(List.of("a", "b"), read(KyraExcel.readRows(file), "First", 10));
            try (var reader = KyraExcel.readRows(new ByteArrayInputStream(bytes.toByteArray()))) {
                assertEquals(List.of("First", "Second"), reader.sheetNames());
                var rows = new ArrayList<ExcelStreamRow>();
                reader.rows("First", row -> {
                    rows.add(row);
                    return rows.size() < 1;
                });
                assertEquals(1, rows.size());
                assertEquals("a", rows.getFirst().value(1));
                assertEquals(1L, rows.getFirst().value(2));
                assertEquals("B1*2", rows.getFirst().formulaAt(2));
                assertEquals(2L, rows.getFirst().value(3));
                assertEquals(List.of("only"), read(reader, "Second", 10));
            }
            var saved = KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray())).sheet("First");
            assertEquals(saved.cell("A2").value(), read(KyraExcel.readRows(file), "First", 10).get(1));
            assertNull(saved.cell("C2").value());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static List<Object> read(StreamingExcelReader reader, String sheet, int limit) throws Exception {
        try (reader) {
            var values = new ArrayList<Object>();
            reader.rows(sheet, row -> {
                values.add(row.value(1));
                return values.size() < limit;
            });
            return values;
        }
    }
}

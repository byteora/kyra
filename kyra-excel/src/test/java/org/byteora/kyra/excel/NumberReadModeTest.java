package org.byteora.kyra.excel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NumberReadModeTest {
    @Test
    void shouldPreserveAmountsAndFormulaCachesWithoutChangingDefaultReads(@TempDir Path directory) throws Exception {
        BigDecimal amount = new BigDecimal("9007199254740993.012300");
        BigInteger id = new BigInteger("-1234567890123456789012345678901234567890");
        ExcelWorkbook workbook = KyraExcel.create();
        workbook.sheet("Sales").row().cell(
                Cell.currency(amount), Cell.number(id), Cell.number(42),
                Cell.formula("=A1", amount), Cell.formula("=B1", id), Cell.formula("=C1+1"),
                Cell.text("00123.00"));
        workbook.sheet("Totals").value("A1", amount).formula("A2", "SUM(A1:A1)");
        Path path = directory.resolve("sales.xlsx");
        workbook.save(path);

        ExcelWorkbook exact = KyraExcel.open(path, NumberReadMode.EXACT);
        ExcelSheet sales = exact.sheet("Sales");
        assertEquals(amount, sales.cell("A1").value());
        assertEquals(id, sales.cell("B1").value());
        assertEquals(BigInteger.valueOf(42), sales.cell("C1").value());
        assertEquals("A1", sales.cell("D1").formula().orElseThrow());
        assertEquals(amount, sales.cell("D1").value());
        assertEquals(id, sales.cell("E1").value());
        assertNull(sales.cell("F1").value());
        assertEquals("00123.00", sales.cell("G1").value());
        assertEquals(amount, exact.sheet("Totals").cell("A2").value());

        ExcelSheet defaults = KyraExcel.open(path).sheet("Sales");
        assertEquals(amount.doubleValue(), defaults.cell("A1").value());
        assertEquals(id.toString(), defaults.cell("B1").value());
        assertEquals(42L, defaults.cell("C1").value());
        assertEquals(amount.doubleValue(), defaults.cell("D1").value());
        assertEquals(id.toString(), defaults.cell("E1").value());
    }

    @Test
    void shouldReadScientificNotationDirectlyFromXmlAndRespectCellTypes() throws Exception {
        // The writer expands BigDecimal to plain text; supply external XLSX notation verbatim.
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            part(zip, "xl/workbook.xml", """
                    <workbook><sheets><sheet name="Data" r:id="rId1"/></sheets></workbook>""");
            part(zip, "xl/_rels/workbook.xml.rels", """
                    <Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""");
            part(zip, "xl/sharedStrings.xml", "<sst><si><t>0001</t></si></sst>");
            part(zip, "xl/worksheets/sheet1.xml", """
                    <worksheet><sheetData><row r="1">
                      <c r="A1" t="n"><v>1E+30</v></c>
                      <c r="B1"><f>A1/3</f><v>-1.23456789012345678900e-20</v></c>
                      <c r="C1" t="str"><v>1E+30</v></c>
                      <c r="D1" t="b"><v>1</v></c>
                      <c r="E1" t="s"><v>0</v></c>
                      <c r="F1" t="n"><v>1e-</v></c>
                      <c r="G1"><v>9223372036854775808</v></c>
                    </row></sheetData></worksheet>""");
        }

        byte[] bytes = output.toByteArray();
        ExcelSheet exact = KyraExcel.read(new ByteArrayInputStream(bytes), NumberReadMode.EXACT).sheet("Data");
        assertEquals(new BigDecimal("1E+30"), exact.cell("A1").value());
        assertEquals(new BigDecimal("-1.23456789012345678900e-20"), exact.cell("B1").value());
        assertEquals("1E+30", exact.cell("C1").value());
        assertEquals(true, exact.cell("D1").value());
        assertEquals("0001", exact.cell("E1").value());
        assertEquals("1e-", exact.cell("F1").value());
        assertEquals(new BigInteger("9223372036854775808"), exact.cell("G1").value());

        ExcelSheet defaults = KyraExcel.read(new ByteArrayInputStream(bytes)).sheet("Data");
        assertEquals(1e30D, defaults.cell("A1").value());
        assertEquals(-1.23456789012345678900e-20D, defaults.cell("B1").value());
        assertEquals("9223372036854775808", defaults.cell("G1").value());
    }

    @Test
    void shouldRejectNullModeBeforeReading() {
        assertThrows(NullPointerException.class, () -> KyraExcel.open(Path.of("missing.xlsx"), null));
        assertThrows(NullPointerException.class, () -> KyraExcel.read(new ByteArrayInputStream(new byte[0]), null));
    }

    private static void part(ZipOutputStream zip, String name, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}

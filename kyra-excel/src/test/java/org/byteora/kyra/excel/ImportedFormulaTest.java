package org.byteora.kyra.excel;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImportedFormulaTest {
    @Test
    void isoDatesKeepTheirTypeAndAreNotIgnoredAsTextBySum() throws IOException {
        var book = readRows("""
                <row><c t="d"><v>2026-12-14</v></c><c><v>2</v></c>
                  <c t="d"><f>A1+0.5</f><v>2026-12-14T12:00:00</v></c>
                  <c><f>SUM(A1:B1)</f></c><c><f>SUM(B1:C1)</f></c></row>
                """);
        String xml = worksheetXml(book);
        assertTrue(xml.contains("t=\"d\"><v>2026-12-14</v>"));
        assertTrue(xml.contains("t=\"d\"><f>A1+0.5</f><v>2026-12-14T12:00:00</v>"));
        var data = reopen(book);
        assertEquals("2026-12-14", data.cell("A1").value());
        assertNull(data.cell("D1").value());
        assertNull(data.cell("E1").value());
        book.sheet("Data").value("A1", "2026-12-14");
        var edited = reopen(book);
        assertNull(edited.cell("C1").value());
        assertEquals(2L, edited.cell("D1").value());
    }

    @Test
    void constantErrorsBlockSumsButIdenticalTextDoesNot() throws IOException {
        var book = readRows("""
                <row><c><v>9</v></c><c t="str"><v>#N/A</v></c><c t="e"><v>#N/A</v></c>
                  <c t="b"><f>A1&gt;1</f><v/></c></row>
                <row><c><f>SUM(A1:C1)</f></c><c><f>SUM(A1:B1)</f></c></row>
                """);
        assertTrue(worksheetXml(book).contains("r=\"C1\" t=\"e\"><v>#N/A</v>"));
        var data = reopen(book);
        assertNull(data.cell("D1").value());
        assertNull(data.cell("A2").value());
        assertEquals(9L, data.cell("B2").value());
        book.sheet("Data").value("A1", 42);
        assertNull(reopen(book).cell("A2").value());
        book.sheet("Data").value("C1", "#N/A");
        assertEquals(42L, reopen(book).cell("A2").value());
    }

    @Test
    void sharedFormulasSurviveDependencyAndGroupEdits() throws IOException {
        var book = readRows("""
                <row r="1"><c r="A1"><v>3</v></c><c r="B1"><v>4</v></c></row>
                <row r="2">
                  <c r="A2"><f t="shared" ref="A2:B2" si="0">A1*2</f><v>6</v></c>
                  <c r="B2"><f t="shared" si="0"/><v>8</v></c>
                </row>
                <row r="3">
                  <c r="A3"><f t="shared" ref="A3:B3" si="1">SUM($A$1:A1)</f><v>3</v></c>
                  <c r="B3"><f t="shared" si="1"/><v>7</v></c>
                </row>
                """);
        var data = book.sheet("Data");
        assertEquals("B1*2", data.cell("B2").formula().orElseThrow());
        var original = reopen(book);
        assertEquals(8L, original.cell("B2").value());
        assertEquals("B1*2", original.cell("B2").formula().orElseThrow());

        data.value("B1", 10);
        var edited = reopen(book);
        assertEquals("A1*2", edited.cell("A2").formula().orElseThrow());
        assertEquals("B1*2", edited.cell("B2").formula().orElseThrow());
        assertNull(edited.cell("A2").value());
        assertNull(edited.cell("B2").value());
        assertEquals("SUM($A$1:B1)", edited.cell("B3").formula().orElseThrow());
        assertEquals(13L, edited.cell("B3").value());

        data.formula("A2", "A1*3");
        data.cell("B3").clearFormula().value(42);
        var independent = reopen(book);
        assertEquals("A1*3", independent.cell("A2").formula().orElseThrow());
        assertEquals("B1*2", independent.cell("B2").formula().orElseThrow());
        assertEquals(3L, independent.cell("A3").value());
        assertTrue(independent.cell("B3").formula().isEmpty());
        assertEquals(42L, independent.cell("B3").value());
    }

    @Test
    void translatesOnlyReferencesEvenWhenTheFollowerPrecedesTheMaster() throws IOException {
        var book = readRows("""
                <row r="3"><c r="C3"><f t="shared" si="7"/></c></row>
                <row r="2"><c r="B2"><f t="shared" ref="B2:C3" si="7">\
                IF(A1="B2""C3",'A1''s'!$B2+C$3+$D$4+LOG10(Z1)+Q1!A1,\
                SUM(A1:B2,A:$B,$1:2,Table1[[A1]:[B2]],XFD1,Name_A1,1E3,Q1!A1:Q1!B2,Q1:Q2!A1))\
                </f></c></row>
                """);
        assertEquals("IF(B2=\"B2\"\"C3\",'A1''s'!$B3+D$3+$D$4+LOG10(AA2)+Q1!B2,"
                        + "SUM(B2:C3,B:$B,$1:3,Table1[[A1]:[B2]],#REF!,Name_A1,1E3,Q1!B2:Q1!C3,Q1:Q2!B2))",
                reopen(book).cell("C3").formula().orElseThrow());
    }

    @Test
    void preservesTypedResultsUntilAnEditAndDoesNotCachePartialSums() throws IOException {
        var book = readRows("""
                <row r="1">
                  <c r="A1" t="str"><f>"A&amp;B"</f><v> A&amp;B_x0001_ </v></c>
                  <c r="B1" t="b"><f>1&gt;0</f><v>1</v></c>
                  <c r="C1" t="str"><f>""</f><v/></c>
                  <c r="D1" t="b"><f>FALSE()</f><v>0</v></c>
                  <c r="E1"><v>12</v></c>
                  <c r="F1" t="str"><f>"#N/A"</f><v>#N/A</v></c>
                  <c r="G1" t="e"><f>NA()</f><v>#N/A</v></c>
                </row>
                <row r="2">
                  <c r="A2"><f>SUM(A1:F1)</f><v/></c>
                  <c r="B2"><f>SUM(A1:G1)</f></c>
                </row>
                """);
        book.sheet("Data").cell("E1").numberFormat("0.00");
        String xml = worksheetXml(book);
        assertTrue(xml.contains("t=\"str\"><f>&quot;A&amp;B&quot;</f><v> A&amp;B_x0001_ </v>"));
        assertTrue(xml.contains("t=\"b\"><f>1&gt;0</f><v>1</v>"));
        assertTrue(xml.contains("t=\"b\"><f>FALSE()</f><v>0</v>"));
        assertTrue(xml.contains("t=\"e\"><f>NA()</f><v>#N/A</v>"));
        assertFalse(xml.contains("<is>"));
        var saved = reopen(book);
        assertEquals(" A&B\u0001 ", saved.cell("A1").value());
        assertEquals(true, saved.cell("B1").value());
        assertEquals("", saved.cell("C1").value());
        assertEquals(false, saved.cell("D1").value());
        assertEquals("#N/A", saved.cell("G1").value());
        assertEquals(12L, saved.cell("A2").value());
        assertNull(saved.cell("B2").value());

        book.sheet("Other").value("A1", 1);
        var edited = reopen(book);
        for (String ref : new String[]{"A1", "B1", "C1", "D1", "F1", "G1", "A2", "B2"}) {
            assertTrue(edited.cell(ref).formula().isPresent(), ref);
            assertNull(edited.cell(ref).value(), ref);
        }
    }

    private static ExcelWorkbook readRows(String rows) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            part(zip, "xl/workbook.xml", """
                    <workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets><sheet name="Data" sheetId="1" r:id="rId1"/></sheets>
                    </workbook>""");
            part(zip, "xl/_rels/workbook.xml.rels", """
                    <Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""");
            part(zip, "xl/worksheets/sheet1.xml", "<worksheet><sheetData>" + rows + "</sheetData></worksheet>");
        }
        return KyraExcel.read(new ByteArrayInputStream(bytes.toByteArray()));
    }

    private static void part(ZipOutputStream zip, String name, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static ByteArrayInputStream write(ExcelWorkbook book) throws IOException {
        var bytes = new ByteArrayOutputStream();
        book.write(bytes);
        return new ByteArrayInputStream(bytes.toByteArray());
    }

    private static ExcelSheet reopen(ExcelWorkbook book) throws IOException {
        return KyraExcel.read(write(book)).sheet("Data");
    }

    private static String worksheetXml(ExcelWorkbook book) throws IOException {
        try (var zip = new ZipInputStream(write(book))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                if ("xl/worksheets/sheet1.xml".equals(entry.getName())) {
                    return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        throw new AssertionError("Missing worksheet");
    }
}

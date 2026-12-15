package org.byteora.kyra.excel;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class XlsxWriter {
    private XlsxWriter() {
    }

    static void write(ExcelWorkbook workbook, OutputStream outputStream) throws IOException {
        var sheets = workbook.sheets().stream().map(ExcelSheet::info).toList();
        try (ZipOutputStream zip = new ZipOutputStream(outputStream, StandardCharsets.UTF_8)) {
            writeWorkbookParts(zip, sheets, workbook.styles(), workbook.date1904(), workbook.activeTab());
            for (int i = 0; i < workbook.sheets().size(); i++) {
                zip.putNextEntry(new ZipEntry("xl/worksheets/sheet" + (i + 1) + ".xml"));
                writeSheet(workbook.sheets().get(i), new SheetXmlWriter(zip, i == workbook.activeTab()));
                zip.closeEntry();
            }
        }
    }

    static void writeWorkbookParts(
            ZipOutputStream zip, List<ExcelWorkbook.SheetInfo> sheets, List<CellStyle> styles, boolean date1904, int activeTab
    ) throws IOException {
        put(zip, "[Content_Types].xml", contentTypes(sheets.size()));
        put(zip, "_rels/.rels", packageRelationships());
        put(zip, "docProps/core.xml", coreProperties());
        put(zip, "docProps/app.xml", appProperties(sheets));
        put(zip, "xl/workbook.xml", workbookXml(sheets, date1904, activeTab));
        put(zip, "xl/_rels/workbook.xml.rels", workbookRelationships(sheets.size()));
        put(zip, "xl/styles.xml", stylesXml(styles));
    }

    private static void put(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String contentTypes(int sheetCount) {
        StringBuilder xml = new StringBuilder(xmlHeader())
                .append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
                .append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
                .append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
                .append("<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>")
                .append("<Override PartName=\"/docProps/app.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/>")
                .append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>")
                .append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>");
        for (int i = 0; i < sheetCount; i++) {
            xml.append("<Override PartName=\"/xl/worksheets/sheet")
                    .append(i + 1)
                    .append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        return xml.append("</Types>").toString();
    }

    private static String packageRelationships() {
        return xmlHeader()
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>"
                + "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" Target=\"docProps/core.xml\"/>"
                + "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties\" Target=\"docProps/app.xml\"/>"
                + "</Relationships>";
    }

    private static String coreProperties() {
        String now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        return xmlHeader()
                + "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
                + "xmlns:dcterms=\"http://purl.org/dc/terms/\" "
                + "xmlns:dcmitype=\"http://purl.org/dc/dcmitype/\" "
                + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">"
                + "<dc:creator>kyra-excel</dc:creator>"
                + "<cp:lastModifiedBy>kyra-excel</cp:lastModifiedBy>"
                + "<dcterms:created xsi:type=\"dcterms:W3CDTF\">" + now + "</dcterms:created>"
                + "<dcterms:modified xsi:type=\"dcterms:W3CDTF\">" + now + "</dcterms:modified>"
                + "</cp:coreProperties>";
    }

    private static String appProperties(List<ExcelWorkbook.SheetInfo> sheets) {
        StringBuilder titles = new StringBuilder();
        for (var sheet : sheets) {
            titles.append("<vt:lpstr>")
                    .append(XmlSupport.escape(sheet.name()))
                    .append("</vt:lpstr>");
        }
        return xmlHeader()
                + "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\" "
                + "xmlns:vt=\"http://schemas.openxmlformats.org/officeDocument/2006/docPropsVTypes\">"
                + "<Application>Microsoft Excel</Application>"
                + "<DocSecurity>0</DocSecurity>"
                + "<ScaleCrop>false</ScaleCrop>"
                + "<HeadingPairs><vt:vector size=\"2\" baseType=\"variant\">"
                + "<vt:variant><vt:lpstr>Worksheets</vt:lpstr></vt:variant>"
                + "<vt:variant><vt:i4>" + sheets.size() + "</vt:i4></vt:variant>"
                + "</vt:vector></HeadingPairs>"
                + "<TitlesOfParts><vt:vector size=\"" + sheets.size() + "\" baseType=\"lpstr\">"
                + titles
                + "</vt:vector></TitlesOfParts>"
                + "<LinksUpToDate>false</LinksUpToDate>"
                + "<SharedDoc>false</SharedDoc>"
                + "<HyperlinksChanged>false</HyperlinksChanged>"
                + "<AppVersion>16.0300</AppVersion>"
                + "</Properties>";
    }

    private static String workbookXml(List<ExcelWorkbook.SheetInfo> sheets, boolean date1904, int activeTab) {
        StringBuilder xml = new StringBuilder(xmlHeader())
                .append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" ")
                .append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">")
                .append(date1904 ? "<workbookPr date1904=\"1\"/>" : "")
                .append("<bookViews><workbookView xWindow=\"0\" yWindow=\"0\" windowWidth=\"12000\" windowHeight=\"7200\"")
                .append(" activeTab=\"").append(activeTab).append("\"/></bookViews>")
                .append("<sheets>");
        for (int i = 0; i < sheets.size(); i++) {
            var sheet = sheets.get(i);
            xml.append("<sheet name=\"").append(XmlSupport.escape(sheet.name())).append('"')
                    .append(" sheetId=\"").append(i + 1).append('"');
            if (!sheet.visible()) xml.append(" state=\"").append(sheet.state()).append('"');
            xml.append(" r:id=\"rId").append(i + 1).append("\"/>");
        }
        return xml.append("</sheets><calcPr calcId=\"0\" fullCalcOnLoad=\"1\"/></workbook>").toString();
    }

    private static String workbookRelationships(int sheetCount) {
        StringBuilder xml = new StringBuilder(xmlHeader())
                .append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
        int relationshipId = 1;
        for (int i = 0; i < sheetCount; i++) {
            xml.append("<Relationship Id=\"rId")
                    .append(relationshipId++)
                    .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet")
                    .append(i + 1)
                    .append(".xml\"/>");
        }
        xml.append("<Relationship Id=\"rId")
                .append(relationshipId)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>");
        return xml.append("</Relationships>").toString();
    }

    private static void writeSheet(ExcelSheet sheet, SheetXmlWriter writer) throws IOException {
        List<ExcelCell> cells = new ArrayList<>();
        int minRow = CellRef.MAX_ROW, minColumn = CellRef.MAX_COLUMN;
        int maxRow = 0, maxColumn = 0;
        for (ExcelCell cell : sheet.cells()) {
            if (cell.value() == null && cell.formula().isEmpty() && cell.styleIndex() == 0) {
                continue;
            }
            cells.add(cell);
            minRow = Math.min(minRow, cell.row());
            minColumn = Math.min(minColumn, cell.column());
            maxRow = Math.max(maxRow, cell.row());
            maxColumn = Math.max(maxColumn, cell.column());
        }
        for (CellRange range : sheet.mergedRegions()) {
            writer.addMerge(range);
            minRow = Math.min(minRow, range.firstRow());
            minColumn = Math.min(minColumn, range.firstColumn());
            maxRow = Math.max(maxRow, range.lastRow());
            maxColumn = Math.max(maxColumn, range.lastColumn());
        }
        cells.sort(Comparator.comparingInt(ExcelCell::row).thenComparingInt(ExcelCell::column));
        var formulas = new FormulaCache(cells, sheet.mergedRegions());
        String dimension = maxRow == 0 ? "A1" : CellRef.toReference(minRow, minColumn);
        if (maxRow > minRow || maxColumn > minColumn) {
            dimension += ":" + CellRef.toReference(maxRow, maxColumn);
        }
        writer.start(dimension, sheet);
        var heights = sheet.rowHeights();
        int index = 0;
        var usedRows = sheet.usedRows();
        while (usedRows.hasNext()) {
            int row = usedRows.nextInt();
            writer.startRow(row, heights.get(row), sheet.hiddenRow(row));
            while (index < cells.size() && cells.get(index).row() == row) {
                writer.cell(cells.get(index++), formulas);
            }
            writer.endRow();
        }
        writer.finish(sheet.mergedRegions());
    }

    static void appendSheetStart(StringBuilder xml, String dimension, ExcelSheet sheet, boolean selected) {
        appendSheetStart(xml, dimension, selected);
        appendColumns(xml, sheet);
        xml.append("<sheetData>");
    }

    static void appendSheetStart(StringBuilder xml, String dimension, Map<Integer, Double> columnWidths,
                                 BitSet hiddenColumns, boolean selected) {
        appendSheetStart(xml, dimension, selected);
        appendColumns(xml, columnWidths, hiddenColumns);
        xml.append("<sheetData>");
    }

    private static void appendSheetStart(StringBuilder xml, String dimension, boolean selected) {
        xml.append(xmlHeader())
                .append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" ")
                .append("xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">");
        if (dimension != null) {
            xml.append("<dimension ref=\"").append(dimension).append("\"/>");
        }
        xml.append("<sheetViews><sheetView");
        if (selected) xml.append(" tabSelected=\"1\"");
        xml.append(" workbookViewId=\"0\"><selection activeCell=\"A1\" sqref=\"A1\"/></sheetView></sheetViews>")
                .append("<sheetFormatPr defaultRowHeight=\"15\"/>");
    }

    private static void appendColumns(StringBuilder xml, ExcelSheet sheet) {
        BitSet hidden = sheet.hiddenColumns();
        BitSet present = (BitSet) hidden.clone();
        sheet.markWidthColumns(present);
        appendColumns(xml, present, sheet::widthAt, hidden);
    }

    private static void appendColumns(StringBuilder xml, Map<Integer, Double> widths, BitSet hidden) {
        if (widths.isEmpty() && hidden.isEmpty()) return;
        BitSet present = (BitSet) hidden.clone();
        widths.keySet().forEach(present::set);
        appendColumns(xml, present, widths::get, hidden);
    }

    private static void appendColumns(StringBuilder xml, BitSet present, IntFunction<Double> widths, BitSet hidden) {
        if (present.isEmpty()) return;
        xml.append("<cols>");
        for (int first = present.nextSetBit(1); first >= 0; ) {
            Double width = widths.apply(first);
            boolean isHidden = hidden.get(first);
            int last = first;
            while (present.get(last + 1) && hidden.get(last + 1) == isHidden
                    && Objects.equals(width, widths.apply(last + 1))) last++;
            xml.append("<col min=\"").append(first).append("\" max=\"").append(last).append('"');
            if (width != null) xml.append(" width=\"").append(formatNumber(width)).append("\" customWidth=\"1\"");
            if (isHidden) xml.append(" hidden=\"1\"");
            xml.append("/>");
            first = present.nextSetBit(last + 1);
        }
        xml.append("</cols>");
    }

    static void appendRowStart(StringBuilder xml, int row, Double height, boolean hidden) {
        xml.append("<row r=\"").append(row).append("\"");
        if (hidden) xml.append(" hidden=\"1\"");
        if (height != null) {
            xml.append(" ht=\"")
                    .append(formatNumber(height))
                    .append("\" customHeight=\"1\"");
        }
        xml.append(">");
    }

    static void appendCellStart(StringBuilder xml, int row, int column, int styleIndex) {
        xml.append("<c r=\"");
        CellRef.appendReference(xml, row, column);
        xml.append("\"");
        if (styleIndex > 0) {
            xml.append(" s=\"").append(styleIndex).append("\"");
        }
    }

    static void appendCell(StringBuilder xml, int row, int column, int styleIndex, Object value, String formula) {
        appendCellStart(xml, row, column, styleIndex);
        if (value instanceof String) {
            xml.append(formula == null ? " t=\"inlineStr\"" : " t=\"str\"");
        } else if (value instanceof Boolean) {
            xml.append(" t=\"b\"");
        } else if (value instanceof ExcelCell.ImportedLiteral literal) {
            xml.append(" t=\"").append(literal.type()).append('"');
        }
        xml.append(">");
        if (formula != null) {
            xml.append("<f>").append(XmlSupport.escape(formula)).append("</f>");
        }
        if (value instanceof String string) {
            if (formula == null) {
                appendInlineString(xml, string);
            } else {
                xml.append("<v>");
                XmlSupport.appendCellText(xml, string);
                xml.append("</v>");
            }
        } else if (value instanceof Boolean bool) {
            xml.append("<v>").append(bool ? 1 : 0).append("</v>");
        } else if (value instanceof ExcelCell.ImportedLiteral literal) {
            xml.append("<v>").append(XmlSupport.escape(literal.literal())).append("</v>");
        } else if (value instanceof ExcelCell.ImportedNumber number) {
            xml.append("<v>").append(number.literal()).append("</v>");
        } else if (value instanceof Number number) {
            xml.append("<v>").append(formatNumber(number)).append("</v>");
        }
        xml.append("</c>");
    }

    private static void appendInlineString(StringBuilder xml, String value) {
        xml.append("<is><t");
        if (needsPreserveSpace(value)) {
            xml.append(" xml:space=\"preserve\"");
        }
        xml.append('>');
        XmlSupport.appendCellText(xml, value);
        xml.append("</t></is>");
    }

    private static boolean needsPreserveSpace(String value) {
        return !value.isEmpty()
                && (Character.isWhitespace(value.charAt(0))
                || Character.isWhitespace(value.charAt(value.length() - 1)));
    }

    static String formatNumber(Number number) {
        if (number instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        if (number instanceof Double || number instanceof Float) {
            Cell.requireFinite(number);
            double value = number.doubleValue();
            // Long.MAX_VALUE rounds up to 2^63 as a double, so the upper bound is exclusive.
            if (value >= -0x1p63 && value < 0x1p63 && value == Math.rint(value)) {
                return Long.toString((long) value);
            }
        }
        return number.toString();
    }

    private static String stylesXml(List<CellStyle> styles) {
        StyleTable table = StyleTable.from(styles);
        StringBuilder xml = new StringBuilder(xmlHeader())
                .append("<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
        if (!table.customNumberFormats().isEmpty()) {
            xml.append("<numFmts count=\"").append(table.customNumberFormats().size()).append("\">");
            for (Map.Entry<String, Integer> entry : table.customNumberFormats().entrySet()) {
                xml.append("<numFmt numFmtId=\"")
                        .append(entry.getValue())
                        .append("\" formatCode=\"");
                XmlSupport.appendStringAttribute(xml, entry.getKey());
                xml.append("\"/>");
            }
            xml.append("</numFmts>");
        }
        xml.append("<fonts count=\"").append(table.fonts().size()).append("\">");
        for (FontStyle font : table.fonts().keySet()) {
            xml.append("<font>");
            if (font.bold()) {
                xml.append("<b/>");
            }
            if (font.italic()) {
                xml.append("<i/>");
            }
            if (font.underline()) {
                xml.append("<u/>");
            }
            xml.append("<sz val=\"").append(formatNumber(font.size())).append("\"/>");
            if (font.color() != null) {
                xml.append("<color rgb=\"").append(font.color()).append("\"/>");
            }
            xml.append("<name val=\"");
            XmlSupport.appendStringAttribute(xml, font.name());
            xml.append("\"/><family val=\"2\"/></font>");
        }
        xml.append("</fonts>");
        xml.append("<fills count=\"").append(table.fills().size() + 2).append("\">")
                .append("<fill><patternFill patternType=\"none\"/></fill>")
                .append("<fill><patternFill patternType=\"gray125\"/></fill>");
        for (String color : table.fills().keySet()) {
            xml.append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"")
                    .append(color)
                    .append("\"/><bgColor indexed=\"64\"/></patternFill></fill>");
        }
        xml.append("</fills>")
                .append("<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>")
                .append("<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>")
                .append("<cellXfs count=\"").append(styles.size()).append("\">");
        for (CellStyle style : styles) {
            int numFmtId = style.numberFormat() == null ? 0 : table.numberFormatId(style.numberFormat());
            int fontId = table.fonts().get(style.font());
            int fillId = style.fillColor() == null ? 0 : table.fills().get(style.fillColor());
            boolean hasAlignment = style.horizontalAlignment() != null || style.verticalAlignment() != null || style.wrapText();
            xml.append("<xf numFmtId=\"")
                    .append(numFmtId)
                    .append("\" fontId=\"")
                    .append(fontId)
                    .append("\" fillId=\"")
                    .append(fillId)
                    .append("\" borderId=\"0\" xfId=\"0\"");
            if (style.numberFormat() != null) {
                xml.append(" applyNumberFormat=\"1\"");
            }
            if (!style.font().equals(FontStyle.DEFAULT)) {
                xml.append(" applyFont=\"1\"");
            }
            if (style.fillColor() != null) {
                xml.append(" applyFill=\"1\"");
            }
            if (hasAlignment) {
                xml.append(" applyAlignment=\"1\"><alignment");
                if (style.horizontalAlignment() != null) {
                    xml.append(" horizontal=\"").append(XmlSupport.escape(style.horizontalAlignment())).append("\"");
                }
                if (style.verticalAlignment() != null) {
                    xml.append(" vertical=\"").append(XmlSupport.escape(style.verticalAlignment())).append("\"");
                }
                if (style.wrapText()) {
                    xml.append(" wrapText=\"1\"");
                }
                xml.append("/></xf>");
            } else {
                xml.append("/>");
            }
        }
        return xml.append("</cellXfs>")
                .append("<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>")
                .append("<dxfs count=\"0\"/><tableStyles count=\"0\" defaultTableStyle=\"TableStyleMedium2\" defaultPivotStyle=\"PivotStyleLight16\"/>")
                .append("</styleSheet>")
                .toString();
    }

    private static String xmlHeader() {
        return "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>";
    }

    private record StyleTable(Map<FontStyle, Integer> fonts, Map<String, Integer> fills,
                              Map<String, Integer> customNumberFormats) {
        static StyleTable from(List<CellStyle> styles) {
            Map<FontStyle, Integer> fonts = new LinkedHashMap<>();
            Map<String, Integer> fills = new LinkedHashMap<>();
            Map<String, Integer> customNumberFormats = new LinkedHashMap<>();
            fonts.put(FontStyle.DEFAULT, 0);
            for (CellStyle style : styles) {
                fonts.putIfAbsent(style.font(), fonts.size());
                if (style.fillColor() != null) {
                    // XLSX reserves fill IDs 0 and 1 for none and gray125.
                    fills.putIfAbsent(style.fillColor(), fills.size() + 2);
                }
                if (style.numberFormat() != null && StyleRegistry.builtInId(style.numberFormat()) == null) {
                    customNumberFormats.putIfAbsent(style.numberFormat(), 164 + customNumberFormats.size());
                }
            }
            return new StyleTable(fonts, fills, customNumberFormats);
        }

        int numberFormatId(String numberFormat) {
            Integer builtIn = StyleRegistry.builtInId(numberFormat);
            if (builtIn != null) {
                return builtIn;
            }
            Integer custom = customNumberFormats.get(numberFormat);
            if (custom == null) {
                throw new IllegalStateException("Number format is not registered: " + numberFormat);
            }
            return custom;
        }
    }
}

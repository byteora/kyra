package org.byteora.kyra.excel;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.w3c.dom.Element;

final class XlsxReader {
    private XlsxReader() {
    }

    @FunctionalInterface
    interface Parts {
        InputStream open(String path) throws IOException;

        default Element xml(String path) throws IOException {
            try (var input = open(path)) {
                return input == null ? null : XmlSupport.parse(input, true);
            }
        }

        default Element workbookRoot() throws IOException {
            String path = "xl/workbook.xml";
            try {
                return xml(path);
            } catch (IllegalArgumentException ex) {
                // Legacy minimal workbooks used a literal r:id without namespace declarations.
                try (var input = open(path)) {
                    Element root = XmlSupport.parse(input, false);
                    if (!"workbook".equals(root.getTagName()) || root.hasAttribute("xmlns") || root.hasAttribute("xmlns:r")) {
                        throw ex;
                    }
                    return root;
                }
            }
        }
    }

    static ExcelWorkbook read(Path path, NumberReadMode numberMode) throws IOException {
        // Seek directly to each requested part. In particular, don't inflate every other
        // worksheet and all embedded images before parsing the first sheet.
        if (path.getFileSystem() == FileSystems.getDefault()) {
            try (ZipFile zip = new ZipFile(path.toFile())) {
                return readParts(name -> {
                    ZipEntry entry = zip.getEntry(name);
                    return entry == null || entry.isDirectory() ? null : zip.getInputStream(entry);
                }, numberMode);
            }
        }
        try (InputStream inputStream = Files.newInputStream(path)) {
            return read(inputStream, numberMode);
        }
    }

    static ExcelWorkbook read(InputStream inputStream, NumberReadMode numberMode) throws IOException {
        Map<String, byte[]> parts = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(inputStream)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.isDirectory()) parts.put(entry.getName(), zip.readAllBytes());
            }
        }
        return readParts(name -> {
            byte[] part = parts.get(name);
            return part == null ? null : new ByteArrayInputStream(part);
        }, numberMode);
    }

    private static ExcelWorkbook readParts(Parts parts, NumberReadMode numberMode) throws IOException {
        Element root = parts.workbookRoot();
        if (root == null) {
            throw new IOException("Invalid xlsx file: missing xl/workbook.xml");
        }

        String date1904 = XmlSupport.attr(XmlSupport.child(root, "workbookPr"), "date1904");
        ExcelWorkbook workbook = new ExcelWorkbook("1".equals(date1904) || "true".equalsIgnoreCase(date1904));
        Relationships relationships = parseRelationships(parts.xml("xl/_rels/workbook.xml.rels"));
        List<String> sharedStrings = parseSharedStrings(parts.xml(relationships.strings()));
        Map<Integer, Integer> styleMap = registerStyles(workbook, parts.xml(relationships.styles()));
        Element sheetsElement = XmlSupport.child(root, "sheets");
        if (sheetsElement == null) {
            throw new IOException("Invalid xlsx file: missing workbook sheets");
        }

        for (Element sheetElement : XmlSupport.children(sheetsElement, "sheet")) {
            String name = XmlSupport.attr(sheetElement, "name");
            String relationshipId = XmlSupport.relationshipId(sheetElement);
            if (relationshipId.isBlank()) {
                throw new IOException("Invalid xlsx file: missing relationship id for sheet " + name);
            }
            String sheetPath = relationships.targets().get(relationshipId);
            if (sheetPath == null) {
                throw new IOException("Invalid xlsx file: missing relationship " + relationshipId + " for sheet " + name);
            }
            Element sheetPart = parts.xml(sheetPath);
            if (sheetPart == null) {
                throw new IOException("Invalid xlsx file: missing worksheet " + sheetPath + " for sheet " + name);
            }
            ExcelSheet sheet = workbook.importSheet(name, XmlSupport.attr(sheetElement, "state"));
            readSheet(sheet, sheetPart, sharedStrings, styleMap, numberMode);
        }

        if (workbook.sheets().isEmpty()) {
            throw new IOException("Invalid xlsx file: workbook contains no sheets");
        }
        Element views = XmlSupport.child(root, "bookViews");
        Element view = views == null ? null : XmlSupport.child(views, "workbookView");
        workbook.loadActiveTab(parseInt(XmlSupport.attr(view, "activeTab"), 0));
        return workbook;
    }

    static List<String> parseSharedStrings(Element root) {
        List<String> values = new ArrayList<>();
        if (root == null) {
            return values;
        }
        for (Element si : XmlSupport.children(root, "si")) {
            values.add(XmlSupport.cellText(si));
        }
        return values;
    }

    record Relationships(Map<String, String> targets, String strings, String styles) {}

    static Relationships parseRelationships(Element root) throws IOException {
        Map<String, String> targets = new HashMap<>();
        // Minimal workbooks sometimes omit the relationships for these conventional paths.
        String strings = "xl/sharedStrings.xml";
        String styles = "xl/styles.xml";
        if (root == null) return new Relationships(targets, strings, styles);
        for (Element relationship : XmlSupport.children(root, "Relationship")) {
            if ("External".equalsIgnoreCase(XmlSupport.attr(relationship, "TargetMode"))) continue;
            String target = XmlSupport.attr(relationship, "Target");
            if (target.isBlank()) continue;
            String path = normalizeWorkbookTarget(target);
            String id = XmlSupport.attr(relationship, "Id");
            if (targets.putIfAbsent(id, path) != null) {
                throw new IOException("Invalid xlsx file: duplicate workbook relationship " + id);
            }
            String type = XmlSupport.attr(relationship, "Type");
            if (type.endsWith("/sharedStrings")) strings = path;
            if (type.endsWith("/styles")) styles = path;
        }
        return new Relationships(targets, strings, styles);
    }

    private static void readSheet(
            ExcelSheet sheet,
            Element root,
            List<String> sharedStrings,
            Map<Integer, Integer> styleMap,
            NumberReadMode numberMode
    ) throws IOException {
        Element sheetData = XmlSupport.child(root, "sheetData");
        if (sheetData == null) {
            throw new IOException("Invalid xlsx file: missing sheetData for sheet " + sheet.name());
        }
        for (Element columns : XmlSupport.children(root, "cols")) {
            for (Element col : XmlSupport.children(columns, "col")) {
                int first = parseInt(XmlSupport.attr(col, "min"), 0);
                int last = parseInt(XmlSupport.attr(col, "max"), first);
                if (first < 1 || last < first || last > CellRef.MAX_COLUMN) continue;
                sheet.hiddenColumns().set(first, last + 1, hidden(col));
                double width = parseDouble(XmlSupport.attr(col, "width"), 0);
                if (width > 0 && Double.isFinite(width)) sheet.addWidthSpan(first, last, width);
            }
        }

        Element mergeCells = XmlSupport.child(root, "mergeCells");
        if (mergeCells != null) {
            for (Element mergeCell : XmlSupport.children(mergeCells, "mergeCell")) {
                String range = XmlSupport.attr(mergeCell, "ref");
                if (!range.isBlank()) {
                    try {
                        sheet.loadMerge(CellRange.parse(range));
                    } catch (IllegalArgumentException ex) {
                        throw new IOException("Invalid merge '" + range + "' in sheet " + sheet.name()
                                + ": " + ex.getMessage(), ex);
                    }
                }
            }
        }

        boolean hasMerges = !sheet.mergedRegions().isEmpty();
        MergedCells shadows = null;
        int shadowRow = 0;
        var sharedFormulas = new SharedFormulas();
        var seenRows = new BitSet();
        var seenColumns = new BitSet();
        int rowNumber = 0;
        for (Element row : XmlSupport.children(sheetData, "row")) {
            var cells = XmlSupport.children(row, "c");
            rowNumber = resolveRow(sheet.name(), row, cells, rowNumber + 1);
            checkRow(sheet.name(), rowNumber, seenRows);
            seenColumns.clear();
            if (hidden(row)) sheet.loadHiddenRow(rowNumber);
            double height = parseDouble(XmlSupport.attr(row, "ht"), 0);
            if (height > 0 && Double.isFinite(height)) {
                sheet.height1Based(rowNumber, height);
            }
            int column = 0;
            for (Element element : cells) {
                String reference = XmlSupport.attr(element, "r");
                CellRef ref;
                try {
                    ref = reference.isBlank() ? new CellRef(rowNumber, column + 1) : CellRef.parse(reference);
                } catch (IllegalArgumentException ex) {
                    throw new IOException("Invalid cell '" + reference + "' in sheet " + sheet.name() + " row " + rowNumber, ex);
                }
                column = ref.column();
                checkCell(sheet.name(), rowNumber, ref, seenColumns);
                int sourceStyle = parseInt(XmlSupport.attr(element, "s"), 0);
                int style = styleMap.getOrDefault(sourceStyle, 0);
                if (hasMerges && sourceStyle == 0 && style == 0 && isEmptyPlaceholder(element)) {
                    // Sweep only rows with candidates, never the full area of a sparse merge.
                    if (shadows == null || ref.row() < shadowRow) {
                        shadows = new MergedCells();
                        sheet.mergedRegions().forEach(shadows::add);
                    }
                    if (ref.row() != shadowRow) {
                        shadowRow = ref.row();
                        shadows.advanceTo(shadowRow);
                    }
                    if (shadows.isShadow(column)) continue;
                }
                ExcelCell cell = sheet.cell(ref.row(), column);
                cell.styleIndex(style);
                Element formula = XmlSupport.child(element, "f");
                String type = XmlSupport.attr(element, "t");
                Object value = readCellValue(element, type, sharedStrings, numberMode, ref);
                if (formula == null) {
                    cell.load(null, value);
                } else {
                    if ((type.isEmpty() || "n".equals(type)) && value instanceof String) {
                        // A malformed numeric cache is not a string result.
                        value = null;
                    }
                    sharedFormulas.load(cell, formula, value);
                }
            }
            // Real cells and heights mark their own rows. Rows containing only synthesized
            // merge placeholders live solely in the merge index, unlike explicit empty rows.
            if (column == 0) sheet.markRow(rowNumber);
        }
        sharedFormulas.finish();
    }

    static void checkRow(String sheet, int row, BitSet seen) throws IOException {
        if (row < 1 || row > CellRef.MAX_ROW) throw new IOException("Invalid row coordinate in sheet " + sheet + ": " + row);
        if (seen.get(row)) throw new IOException("Duplicate row " + row + " in sheet " + sheet);
        seen.set(row);
    }

    static void checkCell(String sheet, int row, CellRef ref, BitSet seen) throws IOException {
        if (ref.row() != row || seen.get(ref.column())) {
            throw new IOException("Conflicting cell " + ref.reference() + " in sheet " + sheet + " row " + row);
        }
        seen.set(ref.column());
    }

    private static int resolveRow(String sheet, Element row, Iterable<Element> cells, int fallback) throws IOException {
        String index = XmlSupport.attr(row, "r");
        try {
            if (index.isBlank()) {
                // A sparse row may omit r, even if the first cell with an address is not first.
                for (Element cell : cells) {
                    String reference = XmlSupport.attr(cell, "r");
                    if (!reference.isBlank()) return CellRef.parse(reference).row();
                }
            }
            int number = index.isBlank() ? fallback : Integer.parseInt(index.strip());
            CellRef.requireValid(number, 1);
            return number;
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid row coordinate in sheet " + sheet + ": " + ex.getMessage(), ex);
        }
    }

    private static boolean isEmptyPlaceholder(Element cell) {
        for (var node = cell.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element) return false;
        }
        return true;
    }

    private static Object readCellValue(
            Element cellElement, String type, List<String> sharedStrings, NumberReadMode numberMode, CellRef cell
    ) throws IOException {
        if ("inlineStr".equals(type)) {
            Element inlineString = XmlSupport.child(cellElement, "is");
            return inlineString == null ? null : XmlSupport.cellText(inlineString);
        }
        return decodeValue(type, XmlSupport.text(XmlSupport.child(cellElement, "v")), sharedStrings, numberMode, cell);
    }

    static Object decodeValue(String type, String raw, List<String> sharedStrings,
                              NumberReadMode numberMode, CellRef cell) throws IOException {
        if (raw == null) return null;
        if ("str".equals(type)) return XmlSupport.decodeCellText(raw);
        raw = raw.strip();
        if (raw.isEmpty()) return null;
        return switch (type) {
            case "s" -> {
                int index = parseInt(raw, -1);
                if (index < 0 || index >= sharedStrings.size()) {
                    throw new IOException("Invalid shared string index " + raw + " at " + cell.reference());
                }
                yield sharedStrings.get(index);
            }
            case "e", "d" -> new ExcelCell.ImportedLiteral(type, raw);
            case "b" -> {
                if ("1".equals(raw) || "true".equalsIgnoreCase(raw)) yield true;
                if ("0".equals(raw) || "false".equalsIgnoreCase(raw)) yield false;
                throw new IOException("Invalid boolean value " + raw + " at " + cell.reference());
            }
            default -> parseNumber(raw, numberMode);
        };
    }

    private static Map<Integer, Integer> registerStyles(ExcelWorkbook workbook, Element root) {
        Map<Integer, Integer> styleMap = new HashMap<>();
        styleMap.put(0, 0);
        if (root == null) {
            return styleMap;
        }
        Map<Integer, String> numberFormats = parseNumberFormats(XmlSupport.child(root, "numFmts"));
        List<FontStyle> fonts = parseFonts(XmlSupport.child(root, "fonts"));
        List<String> fills = parseFills(XmlSupport.child(root, "fills"));
        Element cellXfs = XmlSupport.child(root, "cellXfs");
        if (cellXfs == null) {
            return styleMap;
        }
        int index = 0;
        for (Element xf : XmlSupport.children(cellXfs, "xf")) {
            FontStyle font = getOrDefault(fonts, parseInt(XmlSupport.attr(xf, "fontId"), 0), FontStyle.DEFAULT);
            String fill = getOrDefault(fills, parseInt(XmlSupport.attr(xf, "fillId"), 0), null);
            int numberFormatId = parseInt(XmlSupport.attr(xf, "numFmtId"), 0);
            CellStyle.Builder builder = CellStyle.builder()
                    .font(font)
                    .fillColor(fill)
                    .numberFormat(numberFormats.getOrDefault(numberFormatId, StyleRegistry.builtInFormat(numberFormatId)));
            Element alignment = XmlSupport.child(xf, "alignment");
            if (alignment != null) {
                builder.horizontalAlignment(nullIfBlank(XmlSupport.attr(alignment, "horizontal")))
                        .verticalAlignment(nullIfBlank(XmlSupport.attr(alignment, "vertical")))
                        .wrapText("1".equals(XmlSupport.attr(alignment, "wrapText"))
                                || "true".equalsIgnoreCase(XmlSupport.attr(alignment, "wrapText")));
            }
            styleMap.put(index, workbook.styleIndex(builder.build()));
            index++;
        }
        return styleMap;
    }

    private static Map<Integer, String> parseNumberFormats(Element numFmts) {
        Map<Integer, String> formats = new HashMap<>();
        if (numFmts == null) {
            return formats;
        }
        for (Element numFmt : XmlSupport.children(numFmts, "numFmt")) {
            formats.put(parseInt(XmlSupport.attr(numFmt, "numFmtId"), 0),
                    XmlSupport.decodeCellText(XmlSupport.attr(numFmt, "formatCode")));
        }
        return formats;
    }

    private static List<FontStyle> parseFonts(Element fontsElement) {
        List<FontStyle> fonts = new ArrayList<>();
        if (fontsElement == null) {
            return fonts;
        }
        for (Element font : XmlSupport.children(fontsElement, "font")) {
            FontStyle.Builder builder = FontStyle.builder();
            Element name = XmlSupport.child(font, "name");
            Element size = XmlSupport.child(font, "sz");
            Element color = XmlSupport.child(font, "color");
            if (name != null) {
                builder.name(XmlSupport.decodeCellText(XmlSupport.attr(name, "val")));
            }
            if (size != null) {
                builder.size(parseDouble(XmlSupport.attr(size, "val"), 11D));
            }
            builder.bold(fontFlag(font, "b"))
                    .italic(fontFlag(font, "i"))
                    .underline(fontFlag(font, "u"));
            String rgb = XmlSupport.attr(color, "rgb");
            if (!rgb.isBlank()) {
                builder.color(rgb);
            }
            fonts.add(builder.build());
        }
        return fonts;
    }

    private static boolean fontFlag(Element font, String name) {
        Element flag = XmlSupport.child(font, name);
        if (flag == null) return false;
        String value = XmlSupport.attr(flag, "val");
        return !"0".equals(value) && !"false".equalsIgnoreCase(value) && !"none".equalsIgnoreCase(value);
    }

    private static List<String> parseFills(Element fillsElement) {
        List<String> fills = new ArrayList<>();
        if (fillsElement == null) {
            return fills;
        }
        for (Element fill : XmlSupport.children(fillsElement, "fill")) {
            Element patternFill = XmlSupport.child(fill, "patternFill");
            Element fgColor = patternFill == null ? null : XmlSupport.child(patternFill, "fgColor");
            String rgb = XmlSupport.attr(fgColor, "rgb");
            fills.add(rgb.isBlank() ? null : XmlColor.normalize(rgb));
        }
        return fills;
    }

    private static String normalizeWorkbookTarget(String target) {
        // Resolve relative targets from xl/workbook.xml, keeping legacy xl/... targets.
        String path = target.startsWith("/") ? target.substring(1)
                : target.startsWith("xl/") ? target : "xl/" + target;
        return Path.of(path).normalize().toString().replace(File.separatorChar, '/');
    }

    static Object parseNumber(String raw, NumberReadMode numberMode) {
        try {
            if (raw.contains(".") || raw.contains("E") || raw.contains("e")) {
                BigDecimal exact = new BigDecimal(raw);
                if (numberMode == NumberReadMode.EXACT) {
                    return new ExcelCell.ImportedNumber(raw, exact, exact);
                }
                double value = Double.parseDouble(raw);
                return new ExcelCell.ImportedNumber(raw, exact, Double.isFinite(value) ? value : raw);
            }
            if (numberMode == NumberReadMode.EXACT) return new BigInteger(raw);
            try {
                return Long.parseLong(raw);
            } catch (NumberFormatException overflow) {
                return new ExcelCell.ImportedNumber(raw, new BigInteger(raw), raw);
            }
        } catch (NumberFormatException ex) {
            return raw;
        }
    }

    private static boolean hidden(Element element) {
        String value = XmlSupport.attr(element, "hidden");
        return "1".equals(value) || "true".equalsIgnoreCase(value);
    }

    private static int parseInt(String value, int defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static double parseDouble(String value, double defaultValue) {
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static <T> T getOrDefault(List<T> values, int index, T defaultValue) {
        return index >= 0 && index < values.size() ? values.get(index) : defaultValue;
    }

    private static String nullIfBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }

}

package org.byteora.kyra.excel;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.w3c.dom.Element;

/**
 * Forward-only worksheet reader. A file is read from the ZIP entry directly.
 * A non-seekable stream keeps workbook metadata in memory and spills worksheet XML to temporary files,
 * discarding embedded images and other unused parts.
 */
public final class StreamingExcelReader implements AutoCloseable {
    private final NumberReadMode numberMode;
    private final ZipFile zip;
    private final Path temporary;
    private final Map<String, String> sheets;
    private final Map<String, Path> spilled;
    private final List<String> sharedStrings;
    private boolean closed;

    private StreamingExcelReader(NumberReadMode numberMode, ZipFile zip, Path temporary,
                                 Map<String, String> sheets, Map<String, Path> spilled, List<String> sharedStrings) {
        this.numberMode = numberMode;
        this.zip = zip;
        this.temporary = temporary;
        this.sheets = sheets;
        this.spilled = spilled;
        this.sharedStrings = sharedStrings;
    }

    public static StreamingExcelReader open(Path path) throws IOException {
        return open(path, NumberReadMode.DEFAULT);
    }

    public static StreamingExcelReader open(Path path, NumberReadMode numberMode) throws IOException {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(numberMode, "numberMode");
        if (path.getFileSystem() != FileSystems.getDefault()) {
            try (InputStream input = Files.newInputStream(path)) {
                return read(input, numberMode);
            }
        }
        ZipFile zip = new ZipFile(path.toFile());
        try {
            Element workbook = xml(zip, "xl/workbook.xml");
            Element relationships = xml(zip, "xl/_rels/workbook.xml.rels");
            var links = relationships(relationships);
            return new StreamingExcelReader(numberMode, zip, null, sheets(workbook, links),
                    Map.of(), sharedStrings(zip, links.strings()));
        } catch (RuntimeException | IOException failure) {
            zip.close();
            throw failure;
        }
    }

    public static StreamingExcelReader read(InputStream inputStream) throws IOException {
        return read(inputStream, NumberReadMode.DEFAULT);
    }

    public static StreamingExcelReader read(InputStream inputStream, NumberReadMode numberMode) throws IOException {
        Objects.requireNonNull(inputStream, "inputStream");
        Objects.requireNonNull(numberMode, "numberMode");
        Path temporary = Files.createTempDirectory("kyra-xlsx-");
        Map<String, Path> spilled = new LinkedHashMap<>();
        byte[] workbook = null;
        byte[] relationships = null;
        byte[] strings = null;
        try (ZipInputStream zip = new ZipInputStream(inputStream)) {
            byte[] buffer = new byte[8192];
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName().replace('\\', '/');
                if (name.equals("xl/workbook.xml")) workbook = zip.readAllBytes();
                else if (name.equals("xl/_rels/workbook.xml.rels")) relationships = zip.readAllBytes();
                else if (name.equals("xl/sharedStrings.xml")) strings = zip.readAllBytes();
                else if (name.startsWith("xl/worksheets/") && name.endsWith(".xml") && !name.contains("/_rels/")) {
                    Path file = temporary.resolve(spilled.size() + ".xml");
                    Files.copy(zip, file);
                    spilled.put(name, file);
                } else {
                    while (zip.read(buffer) >= 0) {
                        // Discard images and other unused parts without retaining them.
                    }
                }
            }
        } catch (RuntimeException | IOException failure) {
            delete(temporary);
            throw failure;
        }
        if (workbook == null) {
            delete(temporary);
            throw new IOException("Invalid xlsx file: missing xl/workbook.xml");
        }
        try {
            var links = relationships(relationships == null ? null : XmlSupport.parse(new ByteArrayInputStream(relationships), true));
            var parsed = sheets(XmlSupport.parse(new ByteArrayInputStream(workbook), true), links);
            List<String> shared = strings == null ? List.of() : sharedStrings(new ByteArrayInputStream(strings));
            return new StreamingExcelReader(numberMode, null, temporary, parsed, spilled, shared);
        } catch (RuntimeException failure) {
            delete(temporary);
            throw failure;
        }
    }

    public List<String> sheetNames() {
        return List.copyOf(sheets.keySet());
    }

    public void rows(String sheetName, ExcelRowConsumer consumer) throws IOException {
        Objects.requireNonNull(consumer, "consumer");
        String path = sheets.get(sheetName);
        if (path == null) throw new IOException("Missing worksheet: " + sheetName);
        InputStream input = openSheet(path);
        try {
            readSheet(input, consumer);
        } finally {
            input.close();
        }
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        if (zip != null) zip.close();
        if (temporary != null) delete(temporary);
    }

    private InputStream openSheet(String path) throws IOException {
        if (zip != null) {
            ZipEntry entry = zip.getEntry(path);
            if (entry == null) throw new IOException("Invalid xlsx file: missing worksheet " + path);
            return zip.getInputStream(entry);
        }
        Path file = spilled.get(path);
        if (file == null) throw new IOException("Invalid xlsx file: missing worksheet " + path);
        return Files.newInputStream(file);
    }

    private void readSheet(InputStream input, ExcelRowConsumer consumer) throws IOException {
        XMLStreamReader reader = null;
        try {
            reader = factory().createXMLStreamReader(input);
            var columns = new ArrayList<Integer>();
            var values = new ArrayList<Object>();
            var formulas = new ArrayList<String>();
            int rowNumber = 0;
            int nextColumn = 1;
            String type = "";
            String formula = null;
            String text = null;
            String inline = null;
            int column = 0;
            boolean inCell = false;
            boolean inInline = false;
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    switch (reader.getLocalName()) {
                        case "row" -> {
                            rowNumber = attributeInt(reader, "r", rowNumber + 1);
                            nextColumn = 1;
                            columns.clear();
                            values.clear();
                            formulas.clear();
                        }
                        case "c" -> {
                            inCell = true;
                            type = attribute(reader, "t");
                            String reference = attribute(reader, "r");
                            column = reference.isEmpty() ? nextColumn : CellRef.parse(reference).column();
                            nextColumn = column + 1;
                            formula = null;
                            text = null;
                            inline = null;
                        }
                        case "is" -> inInline = true;
                        case "f" -> formula = reader.getElementText();
                        case "v" -> text = reader.getElementText();
                        case "t" -> {
                            if (inInline) inline = XmlSupport.decodeCellText(reader.getElementText());
                        }
                        default -> {
                        }
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    switch (reader.getLocalName()) {
                        case "is" -> inInline = false;
                        case "c" -> {
                            if (inCell) {
                                columns.add(column);
                                values.add(cellValue(type, text, inline));
                                formulas.add(formula);
                            }
                            inCell = false;
                        }
                        case "row" -> {
                            if (!consumer.accept(snapshot(rowNumber, columns, values, formulas))) return;
                        }
                        default -> {
                        }
                    }
                }
            }
        } catch (XMLStreamException ex) {
            throw new IOException("Invalid worksheet XML", ex);
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (XMLStreamException ignored) {
                    // The input stream is closed by the caller.
                }
            }
        }
    }

    private Object cellValue(String type, String text, String inline) throws IOException {
        if ("inlineStr".equals(type)) return inline;
        if (text == null || text.isBlank()) return null;
        String raw = text.strip();
        return switch (type) {
            case "s" -> {
                int index = parseInt(raw);
                if (index < 0 || index >= sharedStrings.size()) {
                    throw new IOException("Invalid shared string index " + raw);
                }
                yield sharedStrings.get(index);
            }
            case "str" -> XmlSupport.decodeCellText(raw);
            case "b" -> {
                if ("1".equals(raw) || "true".equalsIgnoreCase(raw)) yield true;
                if ("0".equals(raw) || "false".equalsIgnoreCase(raw)) yield false;
                throw new IOException("Invalid boolean value " + raw);
            }
            case "e", "d" -> raw;
            default -> visible(XlsxReader.parseNumber(raw, numberMode));
        };
    }

    private static Object visible(Object parsed) {
        if (parsed instanceof ExcelCell.ImportedNumber number) return number.visible();
        if (parsed instanceof ExcelCell.ImportedLiteral literal) return literal.literal();
        return parsed;
    }

    private static ExcelStreamRow snapshot(int row, List<Integer> columns, List<Object> values, List<String> formulas) {
        int size = columns.size();
        int[] cols = new int[size];
        Object[] stored = new Object[size];
        String[] texts = new String[size];
        for (int i = 0; i < size; i++) {
            cols[i] = columns.get(i);
            stored[i] = values.get(i);
            texts[i] = formulas.get(i);
        }
        return new ExcelStreamRow(row, cols, stored, texts);
    }

    private static XMLInputFactory factory() {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        return factory;
    }

    private static Element xml(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) return null;
        try (InputStream input = zip.getInputStream(entry)) {
            return XmlSupport.parse(input, true);
        }
    }

    private static List<String> sharedStrings(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) return List.of();
        try (InputStream input = zip.getInputStream(entry)) {
            return sharedStrings(input);
        }
    }

    private static List<String> sharedStrings(InputStream input) throws IOException {
        Element root = XmlSupport.parse(input, true);
        var values = new ArrayList<String>();
        for (Element item : XmlSupport.children(root, "si")) values.add(XmlSupport.cellText(item));
        return values;
    }

    private record Links(Map<String, String> targets) {
        String strings() {
            return targets.getOrDefault("sharedStrings", "xl/sharedStrings.xml");
        }
    }

    private static Links relationships(Element root) throws IOException {
        Map<String, String> targets = new LinkedHashMap<>();
        targets.put("sharedStrings", "xl/sharedStrings.xml");
        if (root == null) return new Links(targets);
        for (Element relationship : XmlSupport.children(root, "Relationship")) {
            if ("External".equalsIgnoreCase(XmlSupport.attr(relationship, "TargetMode"))) continue;
            String target = XmlSupport.attr(relationship, "Target");
            if (target.isBlank()) continue;
            String path = normalize(target);
            String id = XmlSupport.attr(relationship, "Id");
            if (targets.putIfAbsent(id, path) != null) {
                throw new IOException("Invalid xlsx file: duplicate workbook relationship " + id);
            }
            if (XmlSupport.attr(relationship, "Type").endsWith("/sharedStrings")) targets.put("sharedStrings", path);
        }
        return new Links(targets);
    }

    private static Map<String, String> sheets(Element workbook, Links links) throws IOException {
        if (workbook == null) throw new IOException("Invalid xlsx file: missing xl/workbook.xml");
        Element container = XmlSupport.child(workbook, "sheets");
        if (container == null) throw new IOException("Invalid xlsx file: missing workbook sheets");
        Map<String, String> names = new LinkedHashMap<>();
        for (Element sheet : XmlSupport.children(container, "sheet")) {
            String name = XmlSupport.attr(sheet, "name");
            String id = XmlSupport.relationshipId(sheet);
            String path = links.targets().get(id);
            if (path == null) throw new IOException("Invalid xlsx file: missing relationship " + id + " for sheet " + name);
            if (names.putIfAbsent(name, path) != null) {
                throw new IOException("Invalid xlsx file: duplicate sheet " + name);
            }
        }
        return names;
    }

    private static String normalize(String target) {
        String path = target.startsWith("/") ? target.substring(1) : target.startsWith("xl/") ? target : "xl/" + target;
        return Path.of(path).normalize().toString().replace('\\', '/');
    }

    private static String attribute(XMLStreamReader reader, String name) {
        String value = reader.getAttributeValue(null, name);
        return value == null ? "" : value;
    }

    private static int attributeInt(XMLStreamReader reader, String name, int fallback) {
        String value = attribute(reader, name);
        if (value.isEmpty()) return fallback;
        return parseInt(value);
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static void delete(Path directory) {
        try (var files = Files.walk(directory)) {
            files.sorted((left, right) -> right.getNameCount() - left.getNameCount()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Temporary worksheet files are best-effort cleanup.
                }
            });
        } catch (IOException ignored) {
            // The directory may already have been removed.
        }
    }
}

package org.byteora.kyra.excel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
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
 * A non-seekable stream stages XML parts until workbook relationships are known.
 * Only worksheets remain on disk during iteration. Shared strings are held in memory.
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
            return load(numberMode, zip, null, Map.of());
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
        try (ZipInputStream zip = new ZipInputStream(inputStream)) {
            byte[] buffer = new byte[8192];
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName().replace('\\', '/');
                if (name.endsWith(".xml") || name.equals("xl/_rels/workbook.xml.rels")) {
                    if (spilled.containsKey(name)) throw new IOException("Duplicate xlsx part: " + name);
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
        try {
            return load(numberMode, null, temporary, spilled);
        } catch (RuntimeException | IOException failure) {
            delete(temporary);
            throw failure;
        }
    }

    private static StreamingExcelReader load(NumberReadMode mode, ZipFile zip, Path temporary,
                                             Map<String, Path> spilled) throws IOException {
        XlsxReader.Parts parts = name -> {
            if (zip != null) {
                ZipEntry entry = zip.getEntry(name);
                return entry == null ? null : zip.getInputStream(entry);
            }
            Path path = spilled.get(name);
            return path == null ? null : Files.newInputStream(path);
        };
        var links = XlsxReader.parseRelationships(parts.xml("xl/_rels/workbook.xml.rels"));
        var sheets = sheets(parts.workbookRoot(), links);
        var strings = XlsxReader.parseSharedStrings(parts.xml(links.strings()));
        if (temporary != null) {
            var keep = new HashSet<>(sheets.values());
            var entries = spilled.entrySet().iterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                if (!keep.contains(entry.getKey())) {
                    Files.delete(entry.getValue());
                    entries.remove();
                }
            }
        }
        return new StreamingExcelReader(mode, zip, temporary, sheets, spilled, strings);
    }

    public List<String> sheetNames() {
        return List.copyOf(sheets.keySet());
    }

    public void rows(String sheetName, ExcelRowConsumer consumer) throws IOException {
        Objects.requireNonNull(consumer, "consumer");
        String path = sheets.get(sheetName);
        if (path == null) throw new IOException("Missing worksheet: " + sheetName);
        if (closed) throw new IOException("Reader is closed");
        try (InputStream input = openSheet(path)) {
            readSheet(input, sheetName, consumer);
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

    private void readSheet(InputStream input, String sheet, ExcelRowConsumer consumer) throws IOException {
        XMLStreamReader reader = null;
        try {
            reader = factory().createXMLStreamReader(input);
            var columns = new ArrayList<Integer>();
            var values = new ArrayList<Object>();
            var formulas = new ArrayList<String>();
            var seenRows = new BitSet();
            var seenColumns = new BitSet();
            int rowNumber = 0;
            boolean inferRow = false;
            int nextColumn = 1;
            String type = "";
            String formula = null;
            String text = null;
            String inline = null;
            int column = 0;
            boolean inCell = false;
            boolean inData = false;
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if ("sheetData".equals(reader.getLocalName())) inData = true;
                    if (!inData) continue;
                    switch (reader.getLocalName()) {
                        case "row" -> {
                            String index = attribute(reader, "r").strip();
                            inferRow = index.isEmpty();
                            rowNumber = inferRow ? rowNumber + 1 : parseInt(index);
                            seenColumns.clear();
                            nextColumn = 1;
                            columns.clear();
                            values.clear();
                            formulas.clear();
                        }
                        case "c" -> {
                            inCell = true;
                            type = attribute(reader, "t");
                            String reference = attribute(reader, "r");
                            try {
                                CellRef ref;
                                if (reference.isBlank()) {
                                    ref = new CellRef(rowNumber, nextColumn);
                                } else {
                                    ref = CellRef.parse(reference);
                                    if (inferRow) rowNumber = ref.row();
                                    inferRow = false;
                                }
                                XlsxReader.checkCell(sheet, rowNumber, ref, seenColumns);
                                column = ref.column();
                            } catch (IllegalArgumentException ex) {
                                throw new IOException("Invalid cell '" + reference + "' in sheet " + sheet, ex);
                            }
                            nextColumn = column + 1;
                            formula = null;
                            text = null;
                            inline = null;
                        }
                        case "is" -> inline = inlineText(reader);
                        case "f" -> formula = reader.getElementText();
                        case "v" -> text = reader.getElementText();
                        default -> {
                        }
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    switch (reader.getLocalName()) {
                        case "sheetData" -> { return; }
                        case "c" -> {
                            if (inCell) {
                                columns.add(column);
                                Object value = "inlineStr".equals(type) ? inline
                                        : XlsxReader.decodeValue(type, text, sharedStrings, numberMode, new CellRef(rowNumber, column));
                                if (formula != null && (type.isEmpty() || "n".equals(type)) && value instanceof String) {
                                    value = null;
                                }
                                values.add(visible(value));
                                formulas.add(formula);
                            }
                            inCell = false;
                        }
                        case "row" -> {
                            if (!inData) continue;
                            XlsxReader.checkRow(sheet, rowNumber, seenRows);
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

    private static String inlineText(XMLStreamReader reader) throws XMLStreamException {
        var runs = new StringBuilder();
        String plain = null;
        boolean run = false;
        int depth = 0;
        while (reader.hasNext()) {
            int event = reader.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                String tag = reader.getLocalName();
                if (depth == 0) run = "r".equals(tag);
                if ("t".equals(tag) && (depth == 0 || depth == 1 && run)) {
                    String text = XmlSupport.decodeCellText(reader.getElementText());
                    if (depth == 0) plain = text;
                    else runs.append(text);
                } else {
                    depth++;
                }
            } else if (event == XMLStreamConstants.END_ELEMENT && --depth < 0) {
                break;
            }
        }
        return plain != null ? plain : runs.toString();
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

    private static Map<String, String> sheets(Element workbook, XlsxReader.Relationships links) throws IOException {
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

    private static String attribute(XMLStreamReader reader, String name) {
        String value = reader.getAttributeValue(null, name);
        return value == null ? "" : value;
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

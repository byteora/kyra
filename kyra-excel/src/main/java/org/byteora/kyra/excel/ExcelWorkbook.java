package org.byteora.kyra.excel;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

public final class ExcelWorkbook {
    record SheetInfo(String name, String state) {
        boolean visible() {
            return state.equals("visible");
        }
    }

    private final List<ExcelSheet> sheets = new ArrayList<>();
    private final Map<String, ExcelSheet> sheetsByName = new HashMap<>();
    private final StyleRegistry styles = new StyleRegistry();
    private final boolean date1904;
    private int activeTab;
    // Imported formulas can depend on edits anywhere in the workbook, even indirectly.
    private boolean dataChanged;

    ExcelWorkbook() {
        this(false);
    }

    ExcelWorkbook(boolean date1904) {
        this.date1904 = date1904;
    }

    boolean date1904() {
        return date1904;
    }

    int activeTab() {
        return activeTab;
    }

    void loadActiveTab(int requested) throws IOException {
        if (requested >= 0 && requested < sheets.size() && sheets.get(requested).info().visible()) {
            activeTab = requested;
            return;
        }
        for (int i = 0; i < sheets.size(); i++) {
            if (sheets.get(i).info().visible()) {
                activeTab = i;
                return;
            }
        }
        throw new IOException("Invalid xlsx file: workbook contains no visible sheets");
    }

    public List<ExcelSheet> sheets() {
        return Collections.unmodifiableList(sheets);
    }

    void markDataChanged() {
        dataChanged = true;
    }

    boolean dataChanged() {
        return dataChanged;
    }

    public ExcelSheet sheet(String name) {
        String displayName = validateSheetName(name);
        String key = sheetKey(displayName);
        var existing = sheetsByName.get(key);
        if (existing != null) return existing;
        // Even a blank sheet changes the result of SHEETS() and other workbook formulas.
        markDataChanged();
        return addSheet(new SheetInfo(displayName, "visible"), key);
    }

    ExcelSheet importSheet(String name, String state) throws IOException {
        String displayName = validateSheetName(name);
        String key = sheetKey(displayName);
        if (sheetsByName.containsKey(key)) {
            throw new IOException("Duplicate xlsx sheet name: " + name);
        }
        String visibility = switch (state) {
            case "", "visible" -> "visible";
            case "hidden", "veryHidden" -> state;
            default -> throw new IOException("Invalid visibility for sheet " + name + ": " + state);
        };
        return addSheet(new SheetInfo(displayName, visibility), key);
    }

    private ExcelSheet addSheet(SheetInfo info, String key) {
        var sheet = new ExcelSheet(this, info);
        sheets.add(sheet);
        sheetsByName.put(key, sheet);
        return sheet;
    }

    public ExcelWorkbook sheet(String name, Consumer<ExcelSheet> consumer) {
        var sheet = sheet(name);
        consumer.accept(sheet);
        return this;
    }

    public void save(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (OutputStream outputStream = Files.newOutputStream(path)) {
            write(outputStream);
        }
    }

    public void write(OutputStream outputStream) throws IOException {
        Objects.requireNonNull(outputStream, "outputStream");
        if (sheets.isEmpty()) {
            sheet("Sheet1");
        }
        XlsxWriter.write(this, outputStream);
    }

    int styleIndex(CellStyle style) {
        return styles.indexOf(style);
    }

    CellStyle style(int index) {
        return styles.get(index);
    }

    List<CellStyle> styles() {
        return styles.styles();
    }

    static String sheetKey(String displayName) {
        return displayName.toLowerCase(Locale.ROOT);
    }

    static String validateSheetName(String name) {
        Objects.requireNonNull(name, "name");
        String value = name.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Sheet name must not be empty");
        }
        if (value.length() > 31) {
            throw new IllegalArgumentException("Sheet name must be 31 characters or fewer");
        }
        if (value.startsWith("'") || value.endsWith("'")) {
            throw new IllegalArgumentException("Sheet name must not start or end with an apostrophe");
        }
        String invalidChars = "[]:*?/\\";
        for (int i = 0; i < value.length();) {
            int ch = value.codePointAt(i);
            if (invalidChars.indexOf(ch) >= 0 || ch < ' ' || ch == 0xFFFE || ch == 0xFFFF
                    || ch >= Character.MIN_SURROGATE && ch <= Character.MAX_SURROGATE) {
                throw new IllegalArgumentException("Sheet name contains an invalid character at index " + i);
            }
            i += Character.charCount(ch);
        }
        if (sheetKey(value).equals("history")) {
            throw new IllegalArgumentException("Sheet name is reserved by Excel: " + value);
        }
        return value;
    }
}

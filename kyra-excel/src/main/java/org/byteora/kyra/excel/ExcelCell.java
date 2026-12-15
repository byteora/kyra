package org.byteora.kyra.excel;

import java.util.Objects;
import java.util.Optional;

public final class ExcelCell {
    // Keep the public read-mode conversion separate from the stored numeric literal.
    // Replacing the cell value also replaces this record, even when the new value is text.
    record ImportedNumber(String literal, Number exact, Object visible) {}
    // Errors and ISO dates are exposed as strings but must not be written back as text.
    record ImportedLiteral(String type, String literal) {}

    private final ExcelSheet sheet;
    private final int row;
    private final int column;
    private Object value;
    private String formula;
    private boolean imported;
    private int styleIndex;

    ExcelCell(ExcelSheet sheet, int row, int column) {
        this.sheet = sheet;
        this.row = row;
        this.column = column;
    }

    public int row() {
        return row;
    }

    public int column() {
        return column;
    }

    public String reference() {
        return CellRef.toReference(row, column);
    }

    public Object value() {
        if (value instanceof ImportedLiteral literal) return literal.literal();
        return value instanceof ImportedNumber number ? number.visible() : value;
    }

    /**
     * Shared formulas are expanded on import so each cell can be edited independently.
     * Only explicit followers are expanded, using A1 references, not R1C1 notation.
     * After data edits, supported local SUM ranges are recalculated on write; other
     * imported formulas are saved without stale results for Excel to recalculate.
     */
    public Optional<String> formula() {
        return Optional.ofNullable(formula);
    }

    public CellStyle style() {
        return sheet.workbook().style(styleIndex);
    }

    public ExcelCell value(Object value) {
        setNormalizedValue(normalizeValue(value));
        return this;
    }

    void setNormalizedValue(Object value) {
        this.value = value;
        imported = false;
        sheet.workbook().markDataChanged();
    }

    public ExcelCell formula(String formula) {
        setNormalizedFormula(normalizeFormula(formula));
        return this;
    }

    void setNormalizedFormula(String normalized) {
        if (!normalized.equals(this.formula)) {
            // Only a value explicitly supplied by the caller can seed a new formula's cache.
            if (this.formula != null || imported) {
                this.value = null;
            }
            this.formula = normalized;
            imported = false;
            sheet.workbook().markDataChanged();
        }
    }

    void load(String formula, Object value) {
        this.formula = formula == null || formula.isBlank() ? null : normalizeFormula(formula);
        this.value = value instanceof ImportedNumber || value instanceof ImportedLiteral ? value : normalizeValue(value);
        imported = true;
    }

    Object valueForWrite() {
        return imported && formula != null && sheet.workbook().dataChanged() ? null : value;
    }

    static String normalizeFormula(String formula) {
        Objects.requireNonNull(formula, "formula");
        XmlSupport.validateFormulaText(formula);
        String normalized = formula.strip();
        if (normalized.startsWith("=")) {
            normalized = normalized.substring(1).stripLeading();
            if (normalized.startsWith("=")) {
                throw new IllegalArgumentException("Formula must not start with multiple '=' signs");
            }
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Formula must not be empty");
        }
        return normalized;
    }

    public ExcelCell clearFormula() {
        if (formula != null) {
            this.formula = null;
            sheet.workbook().markDataChanged();
        }
        return this;
    }

    public ExcelCell style(CellStyle style) {
        this.styleIndex = sheet.workbook().styleIndex(Objects.requireNonNull(style, "style"));
        return this;
    }

    public ExcelCell font(FontStyle font) {
        return style(style().toBuilder().font(font).build());
    }

    public ExcelCell numberFormat(String numberFormat) {
        return style(style().toBuilder().numberFormat(numberFormat).build());
    }

    public ExcelCell fillColor(String rgb) {
        return style(style().toBuilder().fillColor(rgb).build());
    }

    public ExcelCell align(String horizontal, String vertical) {
        return style(style().toBuilder()
                .horizontalAlignment(horizontal)
                .verticalAlignment(vertical)
                .build());
    }

    public ExcelCell align(HorizontalAlign horizontal, VerticalAlign vertical) {
        return style(style().toBuilder()
                .horizontalAlignment(horizontal)
                .verticalAlignment(vertical)
                .build());
    }

    public ExcelCell align(HorizontalAlign horizontal) {
        return style(style().toBuilder().horizontalAlignment(horizontal).build());
    }

    public ExcelCell valign(VerticalAlign vertical) {
        return style(style().toBuilder().verticalAlignment(vertical).build());
    }

    int styleIndex() {
        return styleIndex;
    }

    void styleIndex(int styleIndex) {
        this.styleIndex = styleIndex;
    }

    static Object normalizeValue(Object value) {
        if (value instanceof Number number) return Cell.snapshotNumber(number);
        if (value == null || value instanceof String || value instanceof Boolean) {
            return value;
        }
        return value.toString();
    }
}

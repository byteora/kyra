package org.byteora.kyra.excel;

/** One worksheet row. The reader reuses no instances, and discards the row after the callback. */
public final class ExcelStreamRow {
    private final int row;
    private final int[] columns;
    private final Object[] values;
    private final String[] formulas;

    ExcelStreamRow(int row, int[] columns, Object[] values, String[] formulas) {
        this.row = row;
        this.columns = columns;
        this.values = values;
        this.formulas = formulas;
    }

    public int row() {
        return row;
    }

    public int size() {
        return columns.length;
    }

    public int column(int index) {
        return columns[index];
    }

    public Object valueAt(int index) {
        return values[index];
    }

    public String formulaAt(int index) {
        return formulas[index];
    }

    public Object value(int column) {
        for (int i = 0; i < columns.length; i++) {
            if (columns[i] == column) return values[i];
        }
        return null;
    }
}

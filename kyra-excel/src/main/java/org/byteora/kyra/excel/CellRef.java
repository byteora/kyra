package org.byteora.kyra.excel;

record CellRef(int row, int column) {
    static final int MAX_ROW = 1_048_576;
    static final int MAX_COLUMN = 16_384;

    CellRef {
        requireValid(row, column);
    }

    String reference() {
        return toReference(row, column);
    }

    static CellRef parse(String reference) {
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("Cell reference must not be empty");
        }
        String value = reference.trim();
        int split = 0;
        while (split < value.length() && isColumnLetter(value.charAt(split))) {
            split++;
        }
        if (split == value.length()) {
            throw new IllegalArgumentException("Invalid cell reference: " + reference);
        }
        int column = columnNumber(value, split);
        // Integer.parseInt also accepts a leading '+' and non-ASCII digits. In a
        // formula this would make SUM(A+1) look like a reference to A1.
        int row = 0;
        for (int i = split; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < '0' || ch > '9') {
                throw new IllegalArgumentException("Invalid cell reference: " + reference);
            }
            row = row * 10 + ch - '0';
            if (row > MAX_ROW) throw new IllegalArgumentException("Row is outside xlsx bounds: " + reference);
        }
        return new CellRef(row, column);
    }

    static int parseColumn(String reference) {
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("Column reference must not be empty");
        }
        String value = reference.trim();
        if (!value.isEmpty() && Character.isDigit(value.charAt(value.length() - 1))) {
            return parse(value).column();
        }
        return columnNumber(value, value.length());
    }

    private static boolean isColumnLetter(char ch) {
        return ch >= 'A' && ch <= 'Z' || ch >= 'a' && ch <= 'z';
    }

    private static int columnNumber(String value, int length) {
        if (length < 1 || length > 3) {
            throw new IllegalArgumentException("Invalid column reference: " + value);
        }
        int column = 0;
        for (int i = 0; i < length; i++) {
            char ch = value.charAt(i);
            if (!isColumnLetter(ch)) {
                throw new IllegalArgumentException("Invalid column reference: " + value);
            }
            column = column * 26 + Character.toUpperCase(ch) - 'A' + 1;
        }
        requireValid(1, column);
        return column;
    }

    static String toReference(int row, int column) {
        requireValid(row, column);
        StringBuilder reference = new StringBuilder();
        appendReference(reference, row, column);
        return reference.toString();
    }

    static void appendReference(StringBuilder xml, int row, int column) {
        appendColumn(xml, column);
        xml.append(row);
    }

    private static void appendColumn(StringBuilder xml, int column) {
        if (column > 26) appendColumn(xml, (column - 1) / 26);
        xml.append((char) ('A' + (column - 1) % 26));
    }

    static void requireSpace(int nextColumn, int count) {
        if (count > MAX_COLUMN - nextColumn + 1) {
            throw new IllegalArgumentException("Cells would exceed xlsx column limit: " + MAX_COLUMN);
        }
    }

    static int skipColumns(int nextColumn, int count) {
        if (count < 0 || count > MAX_COLUMN - nextColumn) {
            throw new IllegalArgumentException("Invalid column skip: " + count);
        }
        return nextColumn + count;
    }

    static void requireValid(int row, int column) {
        if (row < 1 || row > MAX_ROW) {
            throw new IllegalArgumentException("Row is outside xlsx bounds: " + row);
        }
        if (column < 1 || column > MAX_COLUMN) {
            throw new IllegalArgumentException("Column is outside xlsx bounds: " + column);
        }
    }
}

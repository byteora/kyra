package org.byteora.kyra.excel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.w3c.dom.Element;

/**
 * Expands explicit shared-formula followers into independent formulas on import. Editing
 * or covering the master with a merge then cannot orphan the other cells on export.
 * This is an A1 translator, not a formula evaluator: R1C1 and relative defined names
 * are not translated, and no cells are synthesized from the master's ref rectangle.
 */
final class SharedFormulas {
    private record Master(int row, int column, String formula) {
        void load(ExcelCell cell, Object value) {
            cell.load(translate(formula, cell.row() - row, cell.column() - column), value);
        }
    }

    private record Pending(String index, ExcelCell cell, Object value) {}

    private final Map<String, Master> masters = new HashMap<>();
    private final List<Pending> pending = new ArrayList<>();

    void load(ExcelCell cell, Element formula, Object value) {
        String text = XmlSupport.text(formula);
        if (!"shared".equals(XmlSupport.attr(formula, "t"))) {
            cell.load(text, value);
            return;
        }
        String index = XmlSupport.attr(formula, "si");
        if (index.isBlank()) {
            throw new IllegalArgumentException("Missing shared formula index at " + cell.reference());
        }
        if (!text.isBlank()) {
            masters.put(index, new Master(cell.row(), cell.column(), text));
            cell.load(text, value);
        } else if (masters.containsKey(index)) {
            masters.get(index).load(cell, value);
        } else {
            pending.add(new Pending(index, cell, value));
        }
    }

    void finish() {
        for (Pending follower : pending) {
            Master master = masters.get(follower.index());
            if (master == null) {
                throw new IllegalArgumentException("Missing shared formula master for " + follower.cell().reference());
            }
            master.load(follower.cell(), follower.value());
        }
    }

    private static final String COLUMN = "\\$?[A-Za-z]{1,3}";
    private static final String ROW = "\\$?[1-9][0-9]{0,6}";
    private static final String NAME_CHAR = "[\\p{L}\\p{M}\\p{N}_.$\\\\]";
    // Skip A1-like sheet names and 3-D qualifiers (Q1:Q2!), but not the first
    // endpoint in Q1!A1:Q1!B2, where A1 follows a sheet qualifier of its own.
    private static final String SHEET = "(?:(?<!!)" + NAME_CHAR + "++:)?" + NAME_CHAR + "++!";
    // Do not match parts of names, exponents, or functions that look like cells (LOG10).
    private static final Pattern TOKEN = Pattern.compile(
            "[\"'\\[]|(?<!" + NAME_CHAR + ")(?:" + SHEET
                    + "|(?:(" + COLUMN + ")(" + ROW + ")"
                    + "|(" + COLUMN + "):(" + COLUMN + ")"
                    + "|(" + ROW + "):(" + ROW + "))(?!" + NAME_CHAR + "|[(!]))");

    private static String translate(String formula, int rows, int columns) {
        var result = new StringBuilder(formula.length());
        var token = TOKEN.matcher(formula);
        int start = 0;
        int next = 0;
        while (token.find(next)) {
            next = token.end();
            char first = formula.charAt(token.start());
            if (first == '"' || first == '\'' || first == '[') {
                next = skipQuoted(formula, token.start());
                continue;
            }
            if (formula.charAt(next - 1) == '!') continue;
            result.append(formula, start, token.start());
            if (token.group(1) != null) {
                result.append(shift(token.group(1), token.group(2), rows, columns));
            } else if (token.group(3) != null) {
                result.append(shift(token.group(3), null, rows, columns)).append(':')
                        .append(shift(token.group(4), null, rows, columns));
            } else {
                result.append(shift(null, token.group(5), rows, columns)).append(':')
                        .append(shift(null, token.group(6), rows, columns));
            }
            start = next;
        }
        return result.append(formula, start, formula.length()).toString();
    }

    // Strings and sheet names escape their delimiter by doubling it. Structured
    // references nest brackets and use an apostrophe to escape special characters.
    private static int skipQuoted(String text, int start) {
        char delimiter = text.charAt(start);
        int depth = 1;
        for (int i = start + 1; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (delimiter == '[') {
                if (ch == '\'') i++;
                else if (ch == '[') depth++;
                else if (ch == ']' && --depth == 0) return i + 1;
            } else if (ch == delimiter) {
                if (i + 1 == text.length() || text.charAt(i + 1) != delimiter) return i + 1;
                i++;
            }
        }
        return text.length();
    }

    private static String shift(String column, String row, int rows, int columns) {
        boolean fixedColumn = column != null && column.startsWith("$");
        boolean fixedRow = row != null && row.startsWith("$");
        int x = 1, y = 1;
        try {
            if (column != null) x = CellRef.parseColumn(fixedColumn ? column.substring(1) : column);
            if (row != null) y = Integer.parseInt(fixedRow ? row.substring(1) : row);
            CellRef.requireValid(y, x);
        } catch (IllegalArgumentException name) {
            // Identifiers outside the original grid (e.g. XFE1) may be defined names.
            return (column == null ? "" : column) + (row == null ? "" : row);
        }
        if (column != null && !fixedColumn) x += columns;
        if (row != null && !fixedRow) y += rows;
        if (x < 1 || x > CellRef.MAX_COLUMN || y < 1 || y > CellRef.MAX_ROW) return "#REF!";
        if (column != null && !fixedColumn) {
            if (row != null && !fixedRow) return CellRef.toReference(y, x);
            String reference = CellRef.toReference(1, x);
            column = reference.substring(0, reference.length() - 1);
        }
        if (row != null && !fixedRow) row = Integer.toString(y);
        return (column == null ? "" : column) + (row == null ? "" : row);
    }
}

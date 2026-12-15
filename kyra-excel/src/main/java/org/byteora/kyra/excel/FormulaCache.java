package org.byteora.kyra.excel;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Per-write cache for local SUM ranges. Unknown or cyclic dependencies are left for Excel. */
final class FormulaCache {
    private static final String REFERENCE = "\\$?[A-Za-z]{1,3}\\$?[1-9][0-9]{0,6}";
    private static final Pattern RANGE = Pattern.compile("\\s*" + REFERENCE + "(?:\\s*:\\s*" + REFERENCE + ")?\\s*");
    private final List<ExcelCell> sortedCells;
    private final List<CellRange> mergedRegions;
    private BitSet shadows;
    private final Map<ExcelCell, Number> results = new IdentityHashMap<>();
    // One completed prefix per output column, scoped to this sheet and save.
    private final Map<Integer, Prefix> prefixes = new HashMap<>();

    private record Prefix(CellRange range, int nextIndex, BigDecimal total) {
        boolean coversStartOf(CellRange other) {
            return range.firstRow() == other.firstRow() && range.lastRow() <= other.lastRow()
                    && range.firstColumn() == other.firstColumn() && range.lastColumn() == other.lastColumn();
        }
    }

    FormulaCache(List<ExcelCell> sortedCells, List<CellRange> mergedRegions) {
        this.sortedCells = sortedCells;
        this.mergedRegions = mergedRegions;
    }

    Object evaluate(ExcelCell cell, String formula, int depth) {
        Object cached = cell.valueForWrite();
        if (cached != null) return cached;
        if (results.containsKey(cell)) return results.get(cell);
        if (depth >= 256 || !formula.regionMatches(true, 0, "SUM(", 0, 4) || !formula.endsWith(")")) {
            return null;
        }
        String argument = formula.substring(4, formula.length() - 1);
        if (!RANGE.matcher(argument).matches()) return null;
        CellRange range;
        try {
            range = CellRange.parse(argument.replace("$", ""));
        } catch (IllegalArgumentException unsupported) {
            return null;
        }
        if (shadows == null) shadows = shadowInputs();
        results.put(cell, null); // Re-entering an unfinished formula indicates a cycle.
        Prefix prefix = prefixes.get(cell.column());
        boolean extend = prefix != null && prefix.coversStartOf(range);
        BigDecimal sum = extend ? prefix.total() : BigDecimal.ZERO;
        int i = extend ? prefix.nextIndex() : firstIndex(range);
        for (; i < sortedCells.size(); i++) {
            var input = sortedCells.get(i);
            if (input.row() > range.lastRow()) break;
            if (input.column() < range.firstColumn() || input.column() > range.lastColumn()
                    || shadows.get(i)) continue;
            Object value = input.valueForWrite();
            String dependency = input.formula().orElse(null);
            if (dependency != null) {
                value = evaluate(input, dependency, depth + 1);
                if (value == null) return null;
            }
            // Let Excel handle errors and ISO dates instead of treating them as ignored text.
            if (value instanceof ExcelCell.ImportedLiteral) return null;
            if (value instanceof ExcelCell.ImportedNumber imported) value = imported.exact();
            if (value instanceof Number number) {
                sum = sum.add(switch (number) {
                    case BigDecimal decimal -> decimal;
                    case BigInteger integer -> new BigDecimal(integer);
                    case Double d -> new BigDecimal(XlsxWriter.formatNumber(d));
                    case Float f -> new BigDecimal(XlsxWriter.formatNumber(f));
                    default -> BigDecimal.valueOf(number.longValue());
                });
            }
        }
        prefixes.put(cell.column(), new Prefix(range, i, sum));
        results.put(cell, sum);
        return sum;
    }

    // A SUM can reference future rows. Index only actual inputs, once per write.
    private BitSet shadowInputs() {
        BitSet inputs = new BitSet();
        if (mergedRegions.isEmpty()) return inputs;
        var merges = new MergedCells();
        mergedRegions.forEach(merges::add);
        int row = 0;
        for (int i = 0; i < sortedCells.size(); i++) {
            ExcelCell cell = sortedCells.get(i);
            if (cell.row() != row) {
                row = cell.row();
                merges.advanceTo(row);
            }
            if (merges.isShadow(cell.column())) inputs.set(i);
        }
        return inputs;
    }

    // Search the writer's existing row-major list instead of visiting every empty coordinate.
    private int firstIndex(CellRange range) {
        int low = 0, high = sortedCells.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            var cell = sortedCells.get(mid);
            if (cell.row() < range.firstRow()
                    || cell.row() == range.firstRow() && cell.column() < range.firstColumn()) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }
}

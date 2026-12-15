package org.byteora.kyra.excel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

final class StyleRegistry {
    // Reader and writer must agree on every built-in XLSX format ID.
    private static final Map<Integer, String> BUILT_INS = Map.ofEntries(
            Map.entry(1, "0"), Map.entry(2, "0.00"), Map.entry(3, "#,##0"), Map.entry(4, "#,##0.00"),
            Map.entry(9, "0%"), Map.entry(10, "0.00%"), Map.entry(11, "0.00E+00"),
            Map.entry(12, "# ?/?"), Map.entry(13, "# ??/??"), Map.entry(14, "m/d/yy"),
            Map.entry(15, "d-mmm-yy"), Map.entry(16, "d-mmm"), Map.entry(17, "mmm-yy"),
            Map.entry(18, "h:mm AM/PM"), Map.entry(19, "h:mm:ss AM/PM"),
            Map.entry(20, "h:mm"), Map.entry(21, "h:mm:ss"), Map.entry(22, "m/d/yy h:mm"),
            Map.entry(37, "#,##0 ;(#,##0)"), Map.entry(38, "#,##0 ;[Red](#,##0)"),
            Map.entry(39, "#,##0.00;(#,##0.00)"), Map.entry(40, "#,##0.00;[Red](#,##0.00)"),
            Map.entry(45, "mm:ss"), Map.entry(46, "[h]:mm:ss"), Map.entry(47, "mmss.0"),
            Map.entry(48, "##0.0E+0"), Map.entry(49, "@")
    );
    private static final Map<String, Integer> BUILT_IN_IDS = BUILT_INS.entrySet().stream()
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getValue, Map.Entry::getKey));

    private final List<CellStyle> styles = new ArrayList<>();
    private final Map<CellStyle, Integer> indices = new HashMap<>();

    StyleRegistry() {
        indexOf(CellStyle.DEFAULT);
    }

    static String builtInFormat(int id) {
        return BUILT_INS.get(id);
    }

    static Integer builtInId(String format) {
        return BUILT_IN_IDS.get(format);
    }

    int indexOf(CellStyle style) {
        Integer known = indices.get(style);
        if (known != null) {
            return known;
        }
        int index = styles.size();
        styles.add(style);
        indices.put(style, index);
        return index;
    }

    CellStyle get(int index) {
        if (index < 0 || index >= styles.size()) {
            return CellStyle.DEFAULT;
        }
        return styles.get(index);
    }

    List<CellStyle> styles() {
        return Collections.unmodifiableList(styles);
    }
}

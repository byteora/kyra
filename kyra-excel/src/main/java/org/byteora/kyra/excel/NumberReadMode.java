package org.byteora.kyra.excel;

/**
 * Controls how numeric cells and cached numeric formula results are returned by
 * {@link ExcelCell#value()}. Types depend on the stored XLSX value, not its display format.
 * Values that cannot be parsed are returned as their original text.
 */
public enum NumberReadMode {
    /**
     * Reads integers as {@link Long} (or {@link String} outside its range) and
     * decimal or scientific notation as {@link Double}.
     */
    DEFAULT,

    /**
     * Reads all integers as {@link java.math.BigInteger} and decimal or scientific
     * notation as {@link java.math.BigDecimal} directly from the stored text.
     * This preserves decimal scale, including trailing zeros present in the file.
     */
    EXACT
}

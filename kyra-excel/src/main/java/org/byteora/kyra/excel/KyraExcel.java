package org.byteora.kyra.excel;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

public final class KyraExcel {
    private KyraExcel() {
    }

    public static ExcelWorkbook create() {
        return new ExcelWorkbook();
    }

    /** Opens an XLSX file using {@link NumberReadMode#DEFAULT}. */
    public static ExcelWorkbook open(Path path) throws IOException {
        return open(path, NumberReadMode.DEFAULT);
    }

    /**
     * Opens an XLSX file with the given numeric conversion for all sheets.
     * Use {@link NumberReadMode#EXACT} to retain the precision stored in the file.
     */
    public static ExcelWorkbook open(Path path, NumberReadMode numberMode) throws IOException {
        return XlsxReader.read(path, Objects.requireNonNull(numberMode, "numberMode"));
    }

    /** Reads and closes an XLSX stream using {@link NumberReadMode#DEFAULT}. */
    public static ExcelWorkbook read(InputStream inputStream) throws IOException {
        return read(inputStream, NumberReadMode.DEFAULT);
    }

    /**
     * Reads and closes an XLSX stream with the given numeric conversion for all sheets.
     * Use {@link NumberReadMode#EXACT} to retain the precision stored in the stream.
     */
    public static ExcelWorkbook read(InputStream inputStream, NumberReadMode numberMode) throws IOException {
        return XlsxReader.read(inputStream, Objects.requireNonNull(numberMode, "numberMode"));
    }

    public static StreamingExcelWorkbook stream(OutputStream outputStream) {
        return new StreamingExcelWorkbook(outputStream);
    }

    public static StreamingExcelWorkbook stream(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        return stream(Files.newOutputStream(path));
    }

    /** Reads worksheet rows directly from a file, without building a DOM. */
    public static StreamingExcelReader readRows(Path path) throws IOException {
        return StreamingExcelReader.open(path);
    }

    /** Reads worksheet rows from a stream. Only the selected sheet is retained, on disk if needed. */
    public static StreamingExcelReader readRows(InputStream inputStream) throws IOException {
        return StreamingExcelReader.read(inputStream);
    }
}

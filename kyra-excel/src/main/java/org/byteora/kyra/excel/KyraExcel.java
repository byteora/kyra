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

    public static ExcelWorkbook open(Path path) throws IOException {
        return XlsxReader.read(path);
    }

    public static ExcelWorkbook read(InputStream inputStream) throws IOException {
        return XlsxReader.read(inputStream);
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
}

package org.byteora.kyra.excel;

import java.io.IOException;

/** Return false to stop reading the current sheet. */
@FunctionalInterface
public interface ExcelRowConsumer {
    boolean accept(ExcelStreamRow row) throws IOException;
}

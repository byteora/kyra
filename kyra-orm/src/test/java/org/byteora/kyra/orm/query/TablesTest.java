package org.byteora.kyra.orm.query;

import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class TablesTest {
    @BeforeEach
    @AfterEach
    void reset() {
        Tables.clear();
    }

    @Test
    void manualEntriesKeepTheirIndexesAcrossInstallationAndReplacement() {
        var first = new TestTable<>(String.class);
        var second = new TestTable<>(Integer.class);
        Tables.register(String.class, first);
        assertSame(first, Tables.get(String.class));
        Tables.register(Integer.class, second);
        var replacement = new TestTable<>(String.class);
        Tables.register(String.class, replacement);
        Tables.installAll();

        assertEquals(2, Tables.size());
        assertEquals(0, Tables.indexOf(String.class));
        assertEquals(1, Tables.indexOf(Integer.class));
        assertSame(replacement, Tables.get(String.class));
        assertSame(second, Tables.get(Integer.class));

        Tables.clear();
        assertEquals(0, Tables.size());
        assertEquals(-1, Tables.indexOf(String.class));
        assertThrows(SqlExecutorException.class, () -> Tables.get(String.class));
    }

    private static final class TestTable<T> extends Table<T> {
        TestTable(Class<T> type) {
            super(type, "test");
        }

        @Override
        public Column<T, ?> idColumn() {
            return null;
        }

        @Override
        public String fieldName(String column) {
            return column;
        }

        @Override
        public String columnName(String field) {
            return field;
        }
    }
}

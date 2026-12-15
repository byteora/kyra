package org.byteora.kyra.json;

import org.byteora.kyra.core.TypeRef;
import org.junit.jupiter.api.Test;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.RandomAccess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonStreamTest {
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Type longs = new TypeRef<List<Long>>() {}.type();

    @Test
    void writesLargeIndexedListsInOnePassBeforeReadingTheLastElement() {
        class Longs extends AbstractList<Long> implements RandomAccess {
            int reads;

            @Override
            public int size() {
                return 100_000;
            }

            @Override
            public Long get(int index) {
                assertEquals(reads++, index);
                return 1234567890123L;
            }
        }
        Longs values = new Longs();
        class Sink extends OutputStream {
            int bytes;

            @Override
            public void write(int b) {
                recordBytes(1);
            }

            @Override
            public void write(byte[] b, int off, int len) {
                recordBytes(len);
            }

            private void recordBytes(int len) {
                if (bytes == 0) {
                    assertTrue(values.reads < values.size());
                }
                bytes += len;
            }
        }
        Sink sink = new Sink();
        mapper.writeTo(sink, values);
        assertEquals(values.size(), values.reads);
        assertEquals(1_400_001, sink.bytes);
        assertEquals("[1,null,4294967296,\"x\",2]", mapper.toJson(Arrays.asList(1, null, 4294967296L, "x", 2)));
    }

    @Test
    void parsesGenericValuesAndReportsErrorsLikeTheByteReader() throws IOException {
        var typed = mapper.readFrom(input("[1,null,3]"), new TypeRef<List<Long>>() {});
        assertEquals(3L, typed.getLast());
        assertEquals("hello", mapper.readFrom(input("\"hello\""), String.class));
        assertEquals(Arrays.asList(1L, null, 3L), mapper.readFrom(input("[1,null,3]"), longs));
        JsonException error = assertThrows(JsonException.class,
                () -> mapper.readFrom(input("[1,null,\"no\"]"), longs));
        assertTrue(error.getMessage().contains("List[2]"), error::getMessage);
        assertThrows(JsonException.class, () -> mapper.readFrom(input("[1] [2]"), longs));
        assertThrows(JsonException.class, () -> mapper.readFrom(input(""), longs));
    }

    @Test
    void propagatesTransportFailuresDuringTokenDecoding() {
        IOException failure = new IOException("connection interrupted");
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw failure;
            }
        };
        InputStream stream = new SequenceInputStream(input("\"hello"), broken);
        assertSame(failure, assertThrows(IOException.class, () -> mapper.readFrom(stream, String.class)));
    }

    @Test
    void customMappersCanStillImplementOnlyTheOriginalMethods() throws IOException {
        JsonMapper custom = new JsonMapper() {
            @Override
            public String toJson(Object value) {
                return mapper.toJson(value);
            }

            @Override
            public <T> T fromJson(String json, Class<T> type) {
                return mapper.fromJson(json, type);
            }

            @Override
            public <T> T fromJson(String json, Type type) {
                assertSame(longs, type);
                return mapper.fromJson(json, type);
            }
        };
        assertEquals(List.of(1L, 2L), custom.readFrom(input("[1,2]"), longs));
        var bytes = new ByteArrayOutputStream();
        var buffered = new BufferedOutputStream(bytes) {
            @Override public void close() { throw new AssertionError("Caller owns the stream"); }
        };
        custom.writeTo(buffered, List.of(1L, 2L));
        assertEquals("[1,2]", bytes.toString(StandardCharsets.UTF_8));
        var failure = new IOException("flush failed");
        var broken = new ByteArrayOutputStream() {
            @Override public void flush() throws IOException { throw failure; }
        };
        assertSame(failure, assertThrows(JsonException.class, () -> custom.writeTo(broken, 1)).getCause());
    }

    private static InputStream input(String json) {
        return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
    }
}

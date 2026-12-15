package org.byteora.kyra.json;

import org.byteora.kyra.core.IEnum;
import org.byteora.kyra.core.runtime.Reflector;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.ObjectWriteContext;
import tools.jackson.core.io.NumberOutput;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.util.ByteArrayBuilder;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.lang.reflect.Array;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

import static org.byteora.kyra.json.JsonMetadata.*;

final class JsonValueWriter {
    private static final Pattern NUMBER_LITERAL = Pattern.compile("-?(?:0|[1-9][0-9]*+)(?:\\.[0-9]++)?(?:[eE][+-]?[0-9]++)?");
    private final JsonFactory jsonFactory;
    private final JsonMetadata metadata;
    private final boolean includeNulls;

    // Reused per thread so the output buffer is grown once and recycled across calls (steady-state
    // buffer allocation ~0). Reentrant toJson (e.g. a handler that calls back) falls back to a fresh
    // writer because the pooled one is marked in-use.
    private final ThreadLocal<StringBuilderWriter> pooledWriter = ThreadLocal.withInitial(() -> new StringBuilderWriter(512));
    // Same per-thread reuse strategy as pooledWriter, but for the UTF-8 byte sink (toBytes).
    private final ThreadLocal<BytesHolder> pooledBytes = ThreadLocal.withInitial(BytesHolder::new);
    private static final ThreadLocal<char[]> NUMBER_CHARS = ThreadLocal.withInitial(() -> new char[24]);

    JsonValueWriter(JsonFactory jsonFactory, JsonMetadata metadata, boolean includeNulls) {
        this.jsonFactory = jsonFactory;
        this.metadata = metadata;
        this.includeNulls = includeNulls;
    }

    String toJson(Object value) {
        // String output always uses the pooled char writer: it produces exactly one String (what the
        // caller wants) and allocates ~40% less than routing through the UTF-8 byte sink, which would
        // add a byte[] materialization plus a byte[]->String decode. Byte-oriented callers that want
        // the fastest large-payload path should use toBytes()/writeTo(OutputStream) instead.
        StringBuilderWriter pooled = pooledWriter.get();
        boolean reuse = !pooled.inUse();
        StringBuilderWriter writer = reuse ? pooled : new StringBuilderWriter(256);
        if (reuse) {
            writer.acquire();
        }
        try {
            try (JsonGenerator generator = jsonFactory.createGenerator(ObjectWriteContext.empty(), writer)) {
                writeRoot(generator, value);
            }
            return writer.toString();
        } catch (JacksonException | IOException ex) {
            throw writeFailure(ex);
        } finally {
            if (reuse) {
                writer.release();
            }
        }
    }

    byte[] toBytes(Object value) {
        // Byte path: the UTF8JsonGenerator writes property names via SerializedString.asQuotedUTF8()
        // (pre-escaped UTF-8, pure arraycopy) and skips the char->String->UTF-8 round trip of toJson.
        BytesHolder pooled = pooledBytes.get();
        boolean reuse = !pooled.inUse;
        ByteArrayBuilder builder = reuse ? pooled.builder : new ByteArrayBuilder(256);
        if (reuse) {
            pooled.inUse = true;
            builder.reset();
        }
        try {
            try (JsonGenerator generator = jsonFactory.createGenerator(ObjectWriteContext.empty(), builder)) {
                writeRoot(generator, value);
            }
            return builder.toByteArray();
        } catch (JacksonException | IOException ex) {
            throw writeFailure(ex);
        } finally {
            if (reuse) {
                pooled.inUse = false;
            } else {
                builder.release();
            }
        }
    }

    void writeTo(OutputStream out, Object value) {
        // AUTO_CLOSE_TARGET is disabled on the factory, so generator.close() flushes and returns its
        // recycler buffers without closing the caller's stream.
        try (JsonGenerator generator = jsonFactory.createGenerator(ObjectWriteContext.empty(), out)) {
            writeRoot(generator, value);
        } catch (JacksonException | IOException ex) {
            throw writeFailure(ex);
        }
    }

    private static JsonException writeFailure(Exception ex) {
        String detail = ex instanceof JacksonException jackson ? jackson.getOriginalMessage() : ex.getMessage();
        return new JsonException("Failed to write JSON: " + detail, ex);
    }

    private void writeRoot(JsonGenerator generator, Object value) throws IOException {
        writeValue(generator, value, value == null ? Object.class : value.getClass(), EMPTY_VARIABLES);
    }

    private static void writeIntNumber(JsonGenerator generator, int value) throws IOException {
        char[] buffer = NUMBER_CHARS.get();
        int length = NumberOutput.outputInt(value, buffer, 0);
        generator.writeNumber(buffer, 0, length);
    }

    private static void writeLongNumber(JsonGenerator generator, long value) throws IOException {
        char[] buffer = NUMBER_CHARS.get();
        int length = NumberOutput.outputLong(value, buffer, 0);
        generator.writeNumber(buffer, 0, length);
    }

    private static void writeFinite(JsonGenerator generator, double value) {
        if (!Double.isFinite(value)) throw new JsonException("Non-finite JSON number: " + value);
        generator.writeNumber(value);
    }

    private static void writeFinite(JsonGenerator generator, float value) {
        if (!Float.isFinite(value)) throw new JsonException("Non-finite JSON number: " + value);
        generator.writeNumber(value);
    }

    private void writeValue(JsonGenerator generator, Object value, Type type, Map<TypeVariable<?>, Type> variables) throws IOException {
        if (value == null) {
            generator.writeNull();
            return;
        }
        Type resolvedType = metadata.resolveValueType(type, variables);
        JsonTypeHandler<Object> handler = metadata.handler(resolvedType);
        if (handler == null && resolvedType != value.getClass() && resolvedType instanceof Class<?> declared
                && !declared.isPrimitive()) {
            handler = metadata.handler(value.getClass());
        }
        if (handler == null && value instanceof Enum<?> constant && constant.getDeclaringClass() != value.getClass()) {
            handler = metadata.handler(constant.getDeclaringClass());
        }
        if (handler != null) {
            handler.write(new WriterContext(generator, variables), value);
            return;
        }
        if (value instanceof IEnum<?> iEnum) {
            writeValue(generator, iEnum.getValue(), Object.class, EMPTY_VARIABLES);
            return;
        }
        if (writeSimpleValue(generator, value)) {
            return;
        }
        if (value.getClass().isArray()) {
            Type arrayType = resolvedType == Object.class ? value.getClass() : resolvedType;
            writeArray(generator, value, Types.arrayElementType(arrayType));
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            writeIterable(generator, iterable, Types.collectionElementType(resolvedType));
            return;
        }
        if (value instanceof Map<?, ?> map) {
            writeMap(generator, map, Types.mapValueType(resolvedType));
            return;
        }
        // Keep declared container type arguments, but use the runtime object plan so Base[]
        // and List<Base> do not discard properties declared by a subtype.
        Class<?> runtimeType = value.getClass();
        Type objectType = Types.rawType(resolvedType) == runtimeType ? resolvedType : runtimeType;
        writeObject(generator, value, objectType, runtimeType);
    }

    private boolean writeSimpleValue(JsonGenerator generator, Object value) throws IOException {
        if (value instanceof String || value instanceof Character) {
            generator.writeString(String.valueOf(value));
        } else if (value instanceof Boolean bool) {
            generator.writeBoolean(bool);
        } else if (value instanceof Integer intValue) {
            writeIntNumber(generator, intValue);
        } else if (value instanceof Long longValue) {
            writeLongNumber(generator, longValue);
        } else if (value instanceof Double doubleValue) {
            writeFinite(generator, doubleValue);
        } else if (value instanceof Float floatValue) {
            writeFinite(generator, floatValue);
        } else if (value instanceof Short shortValue) {
            writeIntNumber(generator, shortValue);
        } else if (value instanceof Byte byteValue) {
            writeIntNumber(generator, byteValue);
        } else if (value instanceof BigInteger bigInteger) {
            generator.writeNumber(bigInteger);
        } else if (value instanceof BigDecimal bigDecimal) {
            generator.writeNumber(bigDecimal);
        } else if (value instanceof Number number) {
            // writeNumber(String) trusts its input. Custom Number implementations need not
            // return a numeric literal from toString().
            String literal = number.toString();
            if (literal == null || !NUMBER_LITERAL.matcher(literal).matches()) {
                throw new JsonException("Invalid JSON number from " + number.getClass().getName());
            }
            generator.writeNumber(literal);
        } else if (value instanceof Enum<?> constant) {
            generator.writeString(constant.name());
        } else if (value instanceof Date date) {
            writeDate(generator, date);
        } else if (value instanceof UUID || value instanceof LocalDate || value instanceof LocalDateTime
                || value instanceof OffsetDateTime || value instanceof Instant || value instanceof ZonedDateTime
                || value instanceof LocalTime || value instanceof OffsetTime) {
            // These types' toString() is already the canonical/ISO-8601 form.
            generator.writeString(value.toString());
        } else {
            return false;
        }
        return true;
    }

    private static void writeDate(JsonGenerator generator, Date date) {
        // JDBC DATE and TIME have no instant. Timestamp.toInstant() preserves nanoseconds.
        if (date instanceof java.sql.Time time) {
            // Both Time.toString() and Time.toLocalTime() drop the stored milliseconds.
            int millis = Math.floorMod(time.getTime(), 1000);
            generator.writeString(millis == 0 ? time.toString()
                    : time.toLocalTime().withNano(millis * 1_000_000).toString());
        } else if (date instanceof java.sql.Date) {
            generator.writeString(date.toString());
        } else {
            generator.writeString(date.toInstant().toString());
        }
    }

    private void writeArray(JsonGenerator generator, Object value, Type elementType) throws IOException {
        Class<?> component = value.getClass().getComponentType();
        if (component != null && component.isPrimitive()) {
            JsonTypeHandler<Object> handler = metadata.handler(component);
            if (handler == null) {
                writePrimitiveArray(generator, value);
                return;
            }
            generator.writeStartArray();
            WriterContext context = new WriterContext(generator, EMPTY_VARIABLES);
            for (int i = 0, length = Array.getLength(value); i < length; i++) {
                handler.write(context, Array.get(value, i));
            }
            generator.writeEndArray();
            return;
        }
        // Reference arrays: cast to Object[] and index directly instead of going through the
        // reflective Array.get, which is markedly slower on the hot per-element loop.
        generator.writeStartArray();
        for (Object element : (Object[]) value) {
            writeValue(generator, element, elementType, EMPTY_VARIABLES);
        }
        generator.writeEndArray();
    }

    /**
     * Serializes a primitive array without boxing each element. {@code int[]}/{@code long[]}
     * delegate to Jackson's bulk {@code writeArray}; floating-point values are checked as
     * they are emitted. {@code byte[]}/{@code char[]} retain their
     * existing semantics (array of numbers / array of single-char strings), not base64.
     */
    private void writePrimitiveArray(JsonGenerator generator, Object value) throws IOException {
        if (value instanceof int[] array) {
            generator.writeArray(array, 0, array.length);
            return;
        }
        if (value instanceof long[] array) {
            generator.writeArray(array, 0, array.length);
            return;
        }
        generator.writeStartArray();
        if (value instanceof boolean[] array) {
            for (boolean element : array) {
                generator.writeBoolean(element);
            }
        } else if (value instanceof byte[] array) {
            for (byte element : array) {
                writeIntNumber(generator, element);
            }
        } else if (value instanceof short[] array) {
            for (short element : array) {
                writeIntNumber(generator, element);
            }
        } else if (value instanceof float[] array) {
            for (float element : array) {
                writeFinite(generator, element);
            }
        } else if (value instanceof double[] array) {
            for (double element : array) {
                writeFinite(generator, element);
            }
        } else if (value instanceof char[] array) {
            for (char element : array) {
                generator.writeString(String.valueOf(element));
            }
        }
        generator.writeEndArray();
    }

    private void writeIterable(JsonGenerator generator, Iterable<?> iterable, Type elementType) throws IOException {
        // The declared element type is constant across the collection, so classify it once instead of
        // re-resolving the type and rescanning handlers on every element inside writeValue.
        Type resolved = metadata.resolveValueType(elementType, EMPTY_VARIABLES);
        int kind = metadata.scalarKind(resolved, Types.rawType(resolved));
        generator.writeStartArray();
        if (iterable instanceof RandomAccess && iterable instanceof List<?> list) {
            writeIndexedElements(generator, list, resolved, kind);
        } else if (kind == KIND_DELEGATE || kind == KIND_ENUM) {
            for (Object element : iterable) {
                writeValue(generator, element, resolved, EMPTY_VARIABLES);
            }
        } else {
            for (Object element : iterable) {
                if (element == null) {
                    generator.writeNull();
                } else {
                    writeScalarByKind(generator, element, kind);
                }
            }
        }
        generator.writeEndArray();
    }

    private void writeIndexedElements(JsonGenerator generator, List<?> list, Type type, int kind) throws IOException {
        // Cache only the current run's scalar kind. Jackson buffers output in bounded chunks;
        // no pre-scan, list-sized primitive copy, or restart for null/mixed elements is needed.
        boolean infer = type == Object.class && metadata.handler(type) == null;
        Class<?> lastType = null;
        for (int i = 0, size = list.size(); i < size; i++) {
            Object element = list.get(i);
            if (element == null) {
                generator.writeNull();
                continue;
            }
            if (infer && lastType != element.getClass()) {
                lastType = element.getClass();
                kind = metadata.scalarKind(lastType, lastType);
            }
            if (kind == KIND_DELEGATE || kind == KIND_ENUM) {
                writeValue(generator, element, type, EMPTY_VARIABLES);
            } else {
                writeScalarByKind(generator, element, kind);
            }
        }
    }

    private void writeMap(JsonGenerator generator, Map<?, ?> map, Type valueType) throws IOException {
        generator.writeStartObject();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                throw new JsonException("JSON object keys cannot be null");
            }
            generator.writeName(String.valueOf(entry.getKey()));
            writeValue(generator, entry.getValue(), valueType, EMPTY_VARIABLES);
        }
        generator.writeEndObject();
    }

    private void writeObject(JsonGenerator generator, Object value, Type type, Class<?> rawType) throws IOException {
        ClassPlan plan = metadata.classPlan(rawType);
        Map<TypeVariable<?>, Type> variables = type == rawType ? plan.rawTypeVariables() : Types.typeVariables(type);
        generator.writeStartObject();
        if (plan.hasFlatten()) {
            FlattenLayout layout = new FlattenLayout(metadata, plan, variables, type, value);
            writeFlattenedFields(generator, layout, layout.root);
        } else {
            for (int i = 0; i < plan.jsonNames().length; i++) {
                writeJsonField(generator, plan.reflector(), plan, value, i, variables, true, "");
            }
        }
        generator.writeEndObject();
    }

    private void writeFlattenedFields(JsonGenerator generator, FlattenLayout layout, FlattenLayout.Node node)
            throws IOException {
        if (node.source == null) return;
        for (int i = 0; i < node.values.length; i++) {
            if (node.plan.flattenPrefixes()[i] == null) {
                writeJsonField(generator, node.plan.reflector(), node.plan, node.source, i, node.variables,
                        node.prefix.isEmpty(), node.prefix);
            } else if (node.values[i] instanceof FlattenLayout.Node child) {
                writeFlattenedFields(generator, layout, child);
            } else if (node.values[i] instanceof FlattenLayout.Dynamic map && map.source() != null) {
                writeFlattenedMap(generator, layout, map);
            }
        }
    }

    private void writeJsonField(JsonGenerator generator, Reflector<Object> reflector, ClassPlan plan, Object value,
                                int index, Map<TypeVariable<?>, Type> variables, boolean noPrefix, String prefix) throws IOException {
        int kind = plan.scalarKinds()[index];
        Class<?> rawType = plan.fieldRawTypes()[index];
        if (isPrimitiveScalar(kind, rawType)) {
            if (noPrefix) {
                generator.writeName(plan.encodedNames()[index]);
            } else {
                generator.writeName(prefix + plan.jsonNames()[index]);
            }
            writePrimitiveScalar(generator, reflector, value, index, kind);
            return;
        }
        Object fieldValue = reflector.get(value, index);
        if (fieldValue == null && !includeNulls) {
            return;
        }
        if (noPrefix) {
            generator.writeName(plan.encodedNames()[index]);
        } else {
            generator.writeName(prefix + plan.jsonNames()[index]);
        }
        if (fieldValue == null) {
            generator.writeNull();
        } else {
            writeScalarOrDelegate(generator, fieldValue, plan, index, variables);
        }
    }

    private void writePrimitiveScalar(JsonGenerator generator, Reflector<Object> reflector, Object value, int index, int kind)
            throws IOException {
        switch (kind) {
            case KIND_BOOLEAN -> generator.writeBoolean(reflector.getBoolean(value, index));
            case KIND_BYTE -> writeIntNumber(generator, reflector.getByte(value, index));
            case KIND_SHORT -> writeIntNumber(generator, reflector.getShort(value, index));
            case KIND_INT -> writeIntNumber(generator, reflector.getInt(value, index));
            case KIND_LONG -> writeLongNumber(generator, reflector.getLong(value, index));
            case KIND_FLOAT -> writeFinite(generator, reflector.getFloat(value, index));
            case KIND_DOUBLE -> writeFinite(generator, reflector.getDouble(value, index));
            default -> throw new IllegalStateException("Unsupported primitive scalar kind: " + kind);
        }
    }

    private void writeScalarOrDelegate(JsonGenerator generator, Object fieldValue, ClassPlan plan, int index,
                                       Map<TypeVariable<?>, Type> variables) throws IOException {
        int kind = plan.scalarKinds()[index];
        if (kind == KIND_ENUM) {
            // Field path can use the per-class pre-encoded constant names, indexed by ordinal.
            generator.writeString(plan.enumConstantNames()[index][((Enum<?>) fieldValue).ordinal()]);
            return;
        }
        if (kind == KIND_DELEGATE) {
            writeValue(generator, fieldValue, plan.fieldTypes()[index], variables);
            return;
        }
        writeScalarByKind(generator, fieldValue, kind);
    }

    /**
     * Writes a boxed scalar value by its precomputed {@code KIND_*}. Excludes {@code KIND_ENUM}
     * (handled via per-class pre-encoded names) and {@code KIND_DELEGATE} (generic engine).
     */
    private static void writeScalarByKind(JsonGenerator generator, Object value, int kind) throws IOException {
        switch (kind) {
            case KIND_STRING -> generator.writeString(value instanceof String s ? s : String.valueOf(value));
            case KIND_BOOLEAN -> generator.writeBoolean((Boolean) value);
            case KIND_INT -> writeIntNumber(generator, ((Number) value).intValue());
            case KIND_LONG -> writeLongNumber(generator, ((Number) value).longValue());
            case KIND_SHORT -> writeIntNumber(generator, ((Number) value).shortValue());
            case KIND_BYTE -> writeIntNumber(generator, ((Number) value).byteValue());
            case KIND_DOUBLE -> writeFinite(generator, ((Number) value).doubleValue());
            case KIND_FLOAT -> writeFinite(generator, ((Number) value).floatValue());
            case KIND_BIG_INTEGER -> generator.writeNumber((BigInteger) value);
            case KIND_BIG_DECIMAL -> generator.writeNumber((BigDecimal) value);
            case KIND_STRINGIFY -> generator.writeString(value.toString());
            case KIND_DATE -> writeDate(generator, (Date) value);
            default -> throw new IllegalStateException("Unsupported scalar kind: " + kind);
        }
    }

    private void writeFlattenedMap(JsonGenerator generator, FlattenLayout layout, FlattenLayout.Dynamic map)
            throws IOException {
        for (Map.Entry<?, ?> entry : map.source().entrySet()) {
            if (entry.getKey() == null) {
                throw new JsonException("JSON object keys cannot be null");
            }
            Object entryValue = entry.getValue();
            if (entryValue == null && !includeNulls) continue;
            String name = map.prefix() + entry.getKey();
            layout.checkMapKey(map, name);
            generator.writeName(name);
            writeValue(generator, entryValue, map.valueType(), EMPTY_VARIABLES);
        }
    }

    /**
     * Per-thread reusable UTF-8 byte sink for {@link #toBytes}. {@code inUse} guards re-entrant
     * serialization (e.g. a handler that calls back into the mapper) by forcing a fresh builder.
     */
    private static final class BytesHolder {
        private final ByteArrayBuilder builder = new ByteArrayBuilder(512);
        private boolean inUse;
    }

    /**
     * Unsynchronized, pre-sized output target. {@link java.io.StringWriter} is backed by a
     * synchronized {@link StringBuffer} (its locking and growth reallocations showed up in
     * profiling); a {@link StringBuilder} avoids both.
     */
    private static final class StringBuilderWriter extends Writer {
        private static final int MAX_RETAINED_CHARS = 1 << 18; // ~256K chars; trim larger buffers.

        private StringBuilder builder;
        private boolean inUse;

        private StringBuilderWriter(int initialCapacity) {
            this.builder = new StringBuilder(initialCapacity);
        }

        private boolean inUse() {
            return inUse;
        }

        private void acquire() {
            inUse = true;
            builder.setLength(0);
        }

        private void release() {
            inUse = false;
            // Avoid permanently retaining a huge buffer after an outsized document.
            if (builder.capacity() > MAX_RETAINED_CHARS) {
                builder = new StringBuilder(512);
            }
        }

        @Override
        public void write(int c) {
            builder.append((char) c);
        }

        @Override
        public void write(char[] buffer, int offset, int length) {
            builder.append(buffer, offset, length);
        }

        @Override
        public void write(String str) {
            builder.append(str);
        }

        @Override
        public void write(String str, int offset, int length) {
            builder.append(str, offset, offset + length);
        }

        @Override
        public Writer append(CharSequence sequence) {
            builder.append(sequence);
            return this;
        }

        @Override
        public Writer append(char c) {
            builder.append(c);
            return this;
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
        }

        @Override
        public String toString() {
            return builder.toString();
        }
    }

    private final class WriterContext implements JsonWriterContext {
        private final JsonGenerator generator;
        private final Map<TypeVariable<?>, Type> variables;

        private WriterContext(JsonGenerator generator, Map<TypeVariable<?>, Type> variables) {
            this.generator = generator;
            this.variables = variables;
        }

        @Override
        public JsonGenerator generator() {
            return generator;
        }

        @Override
        public void write(Object value) {
            write(value, value == null ? Object.class : value.getClass());
        }

        @Override
        public void write(Object value, Type type) {
            try {
                writeValue(generator, value, type, variables);
            } catch (IOException ex) {
                throw new JsonException("Failed to write JSON value", ex);
            }
        }
    }
}

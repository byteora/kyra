package org.byteora.kyra.json;

import org.byteora.kyra.core.TypeRef;
import org.byteora.kyra.core.annotation.Reflect;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class JsonContainerHandlerTest {
    private final JsonMapper mapper = JsonMapper.builder().register(new IntHandler(Integer.class)).build();

    private record IntHandler(Class<?> target) implements JsonTypeHandler<Integer> {
        @Override
        public boolean supports(Type type) {
            return type == target;
        }

        @Override
        public void write(JsonWriterContext context, Integer value) {
            context.write("i" + value);
        }

        @Override
        public Integer read(JsonReaderContext context, Type type) {
            assertEquals(target, type);
            return Integer.valueOf(context.read(String.class).substring(1));
        }
    }

    @Test
    void runtimeHandlerIsIndependentOfContainerAndOutput() {
        List<Integer> values = List.of(1, 2, 3);
        String json = "[\"i1\",\"i2\",\"i3\"]";
        for (Object container : List.of(new ArrayList<>(values), new LinkedList<>(values), values,
                new LinkedHashSet<>(values), values.toArray(), values.toArray(Integer[]::new))) {
            assertEquals(json, mapper.toJson(container));
            assertEquals(json, new String(mapper.toBytes(container), StandardCharsets.UTF_8));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            mapper.writeTo(out, container);
            assertEquals(json, out.toString(StandardCharsets.UTF_8));
        }
        assertEquals("[\"i1\",2,\"i3\"]", mapper.toJson(List.of(1, 2L, 3)));
    }

    @Test
    void nullPositionsDoNotChangeHandlerSelection() {
        for (List<Integer> values : List.of(Arrays.asList(null, 2, 3), Arrays.asList(1, null, 3),
                Arrays.asList(1, 2, null))) {
            String json = mapper.toJson(new LinkedList<>(values));
            assertEquals(json, mapper.toJson(new ArrayList<>(values)));
            assertEquals(json, mapper.toJson(values.toArray(Integer[]::new)));
            assertEquals(values, mapper.fromJson(json, new TypeRef<List<Integer>>() {}));
            assertArrayEquals(values.toArray(), mapper.fromJson(json, Integer[].class));
        }
    }

    @Reflect
    public record Batch<T>(List<T> values) {}

    @Reflect
    public record Dates(java.util.Date date, List<java.util.Date> dates, java.util.Date[] array) {}

    @Test
    void runtimeDateHandlerWorksInDeclaredBaseFieldsAndListsAsItDoesInArrays() {
        var custom = JsonMapper.builder().register(new JsonTypeHandler<java.sql.Date>() {
            @Override public boolean supports(Type type) { return type == java.sql.Date.class; }
            @Override public void write(JsonWriterContext context, java.sql.Date value) {
                context.write("custom:" + value.toLocalDate());
            }
            @Override public java.sql.Date read(JsonReaderContext context, Type type) {
                return java.sql.Date.valueOf(context.read(String.class).substring(7));
            }
        }).build();
        var date = java.sql.Date.valueOf("2026-12-14");
        String value = "\"custom:2026-12-14\"";
        assertEquals(value, custom.toJson(date));
        for (List<java.util.Date> list : List.of(List.<java.util.Date>of(date), new LinkedList<java.util.Date>(List.of(date)))) {
            var data = new Dates(date, list, new java.util.Date[]{date});
            assertEquals("{\"date\":" + value + ",\"dates\":[" + value + "],\"array\":[" + value + "]}",
                    custom.toJson(data));
        }
    }

    @Reflect
    public record Envelope(Batch<Integer> batch) {}

    @Test
    void declaredAndErasedGenericElementsUseTheSameHandler() {
        Batch<Integer> batch = new Batch<>(List.of(1, 2));
        String json = "{\"values\":[\"i1\",\"i2\"]}";
        assertEquals("{\"batch\":" + json + "}", mapper.toJson(new Envelope(batch)));
        assertEquals(json, mapper.toJson(batch));
        assertEquals(batch, mapper.fromJson(json, new TypeRef<Batch<Integer>>() {}));
        assertEquals(List.of(batch.values()), mapper.fromJson("[[\"i1\",\"i2\"]]",
                new TypeRef<List<List<Integer>>>() {}));
    }

    @Reflect
    public record WildcardBatch(List<? extends Integer> values) {}

    @Test
    void wildcardUpperBoundUsesScalarHandler() {
        WildcardBatch batch = new WildcardBatch(List.of(1, 2));
        String json = "{\"values\":[\"i1\",\"i2\"]}";
        assertEquals(json, mapper.toJson(batch));
        assertEquals(batch, mapper.fromJson(json, WildcardBatch.class));
        assertEquals(batch.values(), mapper.fromJson("[\"i1\",\"i2\"]",
                new TypeRef<List<? extends Integer>>() {}));
    }

    @Test
    void declaredObjectHandlerTakesPrecedenceOverInference() {
        JsonMapper objectMapper = JsonMapper.builder().register(new IntHandler(Object.class)).build();
        assertEquals("[\"i1\",\"i2\"]", objectMapper.toJson(List.of(1, 2)));
    }

    @Test
    void primitiveArrayOnlyDelegatesWhenComponentTypeMatches() {
        int[] numbers = {1, 2, 3};
        assertEquals("[1,2,3]", mapper.toJson(numbers));
        JsonMapper primitiveMapper = JsonMapper.builder().register(new IntHandler(int.class)).build();
        String json = "[\"i1\",\"i2\",\"i3\"]";
        assertEquals(json, primitiveMapper.toJson(numbers));
        assertArrayEquals(numbers, primitiveMapper.fromJson(json, int[].class));
    }

    @Test
    void unmatchedScalarListsKeepIndexedFastPath() {
        List<Long> values = new ArrayList<>(List.of(1L, 2L, 3L)) {
            @Override
            public Iterator<Long> iterator() {
                throw new AssertionError("Homogeneous random-access lists should use indexed writes");
            }
        };
        assertEquals("[1,2,3]", JsonMapper.builder().build().toJson(values));
        assertEquals("[1,2,3]", mapper.toJson(values));
    }
}

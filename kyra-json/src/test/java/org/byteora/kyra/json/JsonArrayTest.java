package org.byteora.kyra.json;

import org.byteora.kyra.core.TypeRef;
import org.byteora.kyra.core.annotation.Reflect;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class JsonArrayTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void roundTripsIntArray() {
        int[] value = {1, -2, 3, Integer.MAX_VALUE, Integer.MIN_VALUE};
        String json = mapper.toJson(value);
        assertEquals("[1,-2,3,2147483647,-2147483648]", json);
        assertArrayEquals(value, mapper.fromJson(json, int[].class));
    }

    @Test
    void roundTripsLongArray() {
        long[] value = {1L, -2L, 9_000_000_000L, Long.MAX_VALUE};
        String json = mapper.toJson(value);
        assertArrayEquals(value, mapper.fromJson(json, long[].class));
    }

    @Test
    void roundTripsDoubleArray() {
        double[] value = {1.5, -2.25, 0.0, 100.125};
        String json = mapper.toJson(value);
        assertArrayEquals(value, mapper.fromJson(json, double[].class));
    }

    @Test
    void roundTripsFloatArray() {
        float[] value = {1.5f, -2.25f, 3.0f};
        String json = mapper.toJson(value);
        assertArrayEquals(value, mapper.fromJson(json, float[].class));
    }

    @Test
    void roundTripsShortAndByteArrays() {
        short[] shorts = {1, -2, 300};
        byte[] bytes = {1, -2, 127};
        assertArrayEquals(shorts, mapper.fromJson(mapper.toJson(shorts), short[].class));
        assertArrayEquals(bytes, mapper.fromJson(mapper.toJson(bytes), byte[].class));
    }

    @Test
    void byteArraySerializesAsNumbersNotBase64() {
        byte[] bytes = {1, 2, 3};
        assertEquals("[1,2,3]", mapper.toJson(bytes));
    }

    @Test
    void roundTripsBooleanArray() {
        boolean[] value = {true, false, true};
        String json = mapper.toJson(value);
        assertEquals("[true,false,true]", json);
        assertArrayEquals(value, mapper.fromJson(json, boolean[].class));
    }

    @Test
    void roundTripsCharArray() {
        char[] value = {'a', 'b', 'c'};
        String json = mapper.toJson(value);
        assertEquals("[\"a\",\"b\",\"c\"]", json);
        assertArrayEquals(value, mapper.fromJson(json, char[].class));
    }

    @Test
    void roundTripsReferenceArray() {
        String[] value = {"a", "b", "c"};
        String json = mapper.toJson(value);
        assertEquals("[\"a\",\"b\",\"c\"]", json);
        assertArrayEquals(value, mapper.fromJson(json, String[].class));
    }

    @Test
    void coercesStringsAndFloatsInIntArray() {
        assertArrayEquals(new int[]{1, 2, 3}, mapper.fromJson("[\"1\",2,3.9]", int[].class));
    }

    @Test
    void handlesEmptyArray() {
        assertEquals("[]", mapper.toJson(new int[0]));
        assertArrayEquals(new int[0], mapper.fromJson("[]", int[].class));
    }

    @Test
    void serializesHomogeneousIntegerListWithoutTypeRef() {
        assertEquals("[1,2,3]", mapper.toJson(List.of(1, 2, 3)));
    }

    @Test
    void boxedIntegralElementsKeepNullsAndPrecision() {
        String json = "[1,null,3]";
        assertEquals(Arrays.asList(1, null, 3), mapper.fromJson(json, new TypeRef<List<Integer>>() {}));
        assertEquals(Arrays.asList(1L, null, 3L), mapper.fromJson(json, new TypeRef<List<Long>>() {}));
        assertArrayEquals(new Integer[]{1, null, 3}, mapper.fromJson(json, Integer[].class));
        assertArrayEquals(new Long[]{1L, null, 3L}, mapper.fromJson(json, Long[].class));
        Set<Integer> set = mapper.fromJson("[null,2,null]", new TypeRef<Set<Integer>>() {});
        assertEquals(Arrays.asList(null, 2), set.stream().toList());
        assertEquals(Arrays.asList(null, 9007199254740993L, Long.MAX_VALUE, Long.MIN_VALUE, null),
                mapper.fromJson("[null,9007199254740993.9,9223372036854775807,\"-9223372036854775808\",\"\"]",
                        new TypeRef<List<Long>>() {}));
    }

    @Test
    void numericErrorsReportTheElementIndex() {
        JsonException invalid = assertThrows(JsonException.class,
                () -> mapper.fromJson("[[],[null,\"bad\"]]", new TypeRef<List<List<Integer>>>() {}));
        assertTrue(invalid.getMessage().contains("List[1][1]"), invalid::getMessage);
        JsonException overflow = assertThrows(JsonException.class,
                () -> mapper.fromJson("[null,0,9223372036854775808.0]", new TypeRef<List<Long>>() {}));
        assertTrue(overflow.getMessage().contains("List[2]"), overflow::getMessage);
        JsonException intOverflow = assertThrows(JsonException.class,
                () -> mapper.fromJson("[1,2147483648]", new TypeRef<List<Integer>>() {}));
        assertTrue(intOverflow.getMessage().contains("List[1]"), intOverflow::getMessage);
    }

    @Test
    void primitiveArraysKeepTheirOwnCoercionRules() {
        assertArrayEquals(new long[]{9007199254740993L, -2},
                mapper.fromJson("[9007199254740993.9,-2.9]", long[].class));
        JsonException overflow = assertThrows(JsonException.class,
                () -> mapper.fromJson("[1,2147483648]", int[].class));
        assertTrue(overflow.getMessage().contains("int[][1]"), overflow::getMessage);
        assertThrows(JsonException.class, () -> mapper.fromJson("[1,null,3]", int[].class));
        assertThrows(JsonException.class, () -> mapper.fromJson("[1,null,3]", long[].class));
    }

    @Reflect
    public record Lists(List<Integer> ints, List<Long> longs, List<String> strings) {}

    @Test
    void rejectsMismatchedElementsWithoutReadingIntoTheirChildren() {
        JsonException scalar = assertThrows(JsonException.class, () ->
                mapper.fromJson("[{\"a\":1},\"x\"]", new TypeRef<List<String>>() {}));
        assertTrue(scalar.getMessage().contains("List[0]"), scalar::getMessage);
        JsonException nested = assertThrows(JsonException.class, () ->
                mapper.fromJson("{\"strings\":[\"x\",[]]}", Lists.class));
        assertTrue(nested.getMessage().contains("Lists.strings[1]"), nested::getMessage);
        JsonException object = assertThrows(JsonException.class, () ->
                mapper.fromJson("[null,{},1]", new TypeRef<List<Lists>>() {}));
        assertTrue(object.getMessage().contains("List[2]"), object::getMessage);
        assertThrows(JsonException.class, () -> mapper.fromJson("[[]]", Lists[].class));
        assertArrayEquals(new String[]{"1", "true", null}, mapper.fromJson("[1,true,null]", String[].class));
    }

    @Test
    void honorsConcreteAndSortedContainerTypes() {
        TreeMap<String, LinkedList<Integer>> result = mapper.fromJson("{\"z\":[],\"a\":[2,1]}",
                new TypeRef<TreeMap<String, LinkedList<Integer>>>() {});
        assertEquals("a", result.firstKey());
        assertEquals(2, result.get("a").getFirst());
        SortedSet<Integer> sorted = mapper.fromJson("[2,1,2]", new TypeRef<SortedSet<Integer>>() {});
        assertEquals(List.of(1, 2), List.copyOf(sorted));
        JsonException invalid = assertThrows(JsonException.class, () ->
                mapper.fromJson("[1,null]", new TypeRef<SortedSet<Integer>>() {}));
        assertTrue(invalid.getMessage().contains("SortedSet[1]"), invalid::getMessage);
        assertThrows(JsonException.class, () -> mapper.fromJson("[]", new TypeRef<SequentialList<Integer>>() {}));
        assertThrows(JsonException.class, () -> mapper.fromJson("{}", new TypeRef<java.util.WeakHashMap<String, Integer>>() {}));
    }

    @Test
    void untypedIntegersWidenOnlyOutsideLongRange() {
        BigInteger above = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);
        BigInteger below = BigInteger.valueOf(Long.MIN_VALUE).subtract(BigInteger.ONE);
        assertEquals(above, mapper.fromJson(above.toString(), Object.class));
        var values = List.of(1L, Long.MAX_VALUE, Long.MIN_VALUE, above, below);
        Map<String, Object> result = mapper.fromBytes(mapper.toBytes(Map.of("values", values)),
                new TypeRef<Map<String, Object>>() {});
        assertEquals(values, result.get("values"));
        assertThrows(JsonException.class, () -> mapper.fromJson(above.toString(), Long.class));
    }

    private static final class SequentialList<T> extends LinkedList<T> {
        @Override
        public T get(int index) {
            throw new AssertionError("Sequential lists must be iterated");
        }
    }

    @Test
    void sequentialListsNeverUseIndexedFastPaths() {
        var ints = new SequentialList<Integer>();
        ints.addAll(Arrays.asList(1, null, 3));
        var longs = new SequentialList<Long>();
        longs.add(Long.MAX_VALUE);
        var strings = new SequentialList<String>();
        strings.add("a");
        assertEquals("[1,null,3]", mapper.toJson(ints));
        assertEquals("{\"ints\":[1,null,3],\"longs\":[9223372036854775807],\"strings\":[\"a\"]}",
                mapper.toJson(new Lists(ints, longs, strings)));
        assertEquals("[1,null,3]", mapper.toJson(Arrays.asList(1, null, 3)));
    }
}

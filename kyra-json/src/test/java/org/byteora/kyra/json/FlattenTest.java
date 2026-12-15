package org.byteora.kyra.json;

import org.byteora.kyra.core.annotation.Reflect;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FlattenTest {

    @Reflect(annotationMetadata = true)
    public static final class Point {
        public int x;
        public int y;
    }

    @Reflect(annotationMetadata = true)
    public static final class Envelope {
        public int code;
        @Flatten
        public Map<String, Object> ext;
        @Flatten
        public Point body;
    }

    @Reflect(annotationMetadata = true)
    public static class Msg<T> {
        public int code;
        @Flatten
        public Map<String, Object> ext;
        @Flatten
        public T payload;
    }

    @Reflect(annotationMetadata = true)
    public static final class TwoPoints {
        @Flatten(prefix = "a_")
        public Point first;
        @Flatten(prefix = "b_")
        public Point second;
    }

    @Reflect(annotationMetadata = true)
    public static final class Nested {
        @Flatten(prefix = "p_")
        public TwoPoints points;
        @Flatten(prefix = "extra_")
        public Map<String, Integer> extras;
    }

    @Reflect(annotationMetadata = true)
    public static final class Cycle {
        @Flatten
        public Cycle next;
    }

    @Reflect(annotationMetadata = true)
    public static final class Ambiguous {
        @Flatten
        public Point first;
        @Flatten
        public Point second;
    }

    @Reflect(annotationMetadata = true)
    public static final class NestedEnvelope {
        @Flatten
        public Map<String, Object> ext;
        @Flatten
        public Nested child;
    }

    @Reflect(annotationMetadata = true)
    public static final class AliasEnvelope {
        @org.byteora.kyra.core.annotation.Alias("external")
        public String internal;
        @Flatten
        public Map<String, Object> extras;
    }

    @Reflect
    public record TypedMessage(Msg<Point> message) {}

    @Test
    void erasedNullChildDoesNotSilentlyClaimDynamicKeysOnRead() {
        JsonMapper mapper = JsonMapper.builder().build();
        Msg<Point> msg = new Msg<>();
        msg.ext = Map.of("x", 42);
        assertThrows(JsonException.class, () -> mapper.toJson(msg));
        assertThrows(JsonException.class, () -> mapper.toJson(new TypedMessage(msg)));
        msg.ext = Map.of("other", 1L);
        TypedMessage typed = mapper.fromJson(mapper.toJson(new TypedMessage(msg)), TypedMessage.class);
        assertEquals(msg.ext, typed.message().ext);
        assertNull(typed.message().payload);
    }

    @Test
    void mapKeysCannotPopulateAnAbsentChildOrAnOmittedProperty() {
        JsonMapper mapper = JsonMapper.builder().build();
        Envelope envelope = new Envelope();
        envelope.ext = Map.of("x", 42);
        JsonException error = assertThrows(JsonException.class, () -> mapper.toJson(envelope));
        assertTrue(error.getMessage().contains("x"), error::getMessage);
        AliasEnvelope alias = new AliasEnvelope();
        for (String key : java.util.List.of("internal", "external")) {
            alias.extras = Map.of(key, "value");
            assertThrows(JsonException.class, () -> mapper.toBytes(alias));
        }
        NestedEnvelope nested = new NestedEnvelope();
        for (String key : java.util.List.of("p_a_x", "extra_count")) {
            nested.ext = Map.of(key, 1);
            assertThrows(JsonException.class, () -> mapper.writeTo(java.io.OutputStream.nullOutputStream(), nested));
        }
        nested.ext = Map.of("other", 1L);
        NestedEnvelope copy = mapper.fromJson(mapper.toJson(nested), NestedEnvelope.class);
        assertEquals(nested.ext, copy.ext);
        assertNull(copy.child);
    }

    @Test
    void nestedFlattenRoutesBeforeCatchAllAndKeepsAbsentBranchesNull() {
        JsonMapper mapper = JsonMapper.builder().failOnUnknownProperties(true).build();
        var type = new TypeRef<Msg<Nested>>() {};
        String json = "{\"code\":20,\"other\":4,\"p_a_x\":7,\"p_a_y\":8,\"extra_count\":3}";
        Msg<Nested> msg = mapper.fromJson(json, type);
        assertEquals(Map.of("other", 4L), msg.ext);
        assertEquals(7, msg.payload.points.first.x);
        assertEquals(8, msg.payload.points.first.y);
        assertNull(msg.payload.points.second);
        assertEquals(Map.of("count", 3), msg.payload.extras);
        assertEquals(json, mapper.toJson(msg));
        assertNull(mapper.fromJson("{\"code\":20}", type).payload);
        assertEquals(Map.of("count", 3), mapper.fromJson("{\"extra_count\":3}", type).payload.extras);
        assertThrows(JsonException.class, () -> mapper.fromJson("{}", Cycle.class));
    }

    @Test
    void duplicateNamesFailInsteadOfReplacingValues() {
        JsonMapper mapper = JsonMapper.builder().build();
        Map<Object, String> keys = new LinkedHashMap<>();
        keys.put(1, "one");
        keys.put("1", "two");
        assertThrows(JsonException.class, () -> mapper.toJson(keys));
        assertEquals("{\"1\":\"one\"}", mapper.toJson(Map.of(1, "one")));
        Envelope envelope = new Envelope();
        envelope.ext = Map.of("code", 99);
        JsonException error = assertThrows(JsonException.class, () -> mapper.toBytes(envelope));
        assertTrue(error.getMessage().contains("code"), error::getMessage);
        envelope.body = new Point();
        envelope.ext = Map.of("x", 42);
        assertThrows(JsonException.class, () -> mapper.toJson(envelope));
        assertThrows(JsonException.class, () -> mapper.fromJson("{\"x\":1,\"x\":2}", Object.class));
        assertThrows(JsonException.class, () -> mapper.fromJson("{\"x\":1}", Ambiguous.class));
        assertThrows(JsonException.class, () -> mapper.fromJson("{}", new TypeRef<Msg<Envelope>>() {}));
    }

    @Test
    void flattensMapAndObjectIntoParent() {
        JsonMapper mapper = JsonMapper.builder().build();
        Envelope envelope = new Envelope();
        envelope.code = 1;
        envelope.ext = new LinkedHashMap<>();
        envelope.ext.put("a", 1);
        envelope.ext.put("b", 2);
        envelope.body = new Point();
        envelope.body.x = 3;
        envelope.body.y = 4;

        String json = mapper.toJson(envelope);
        assertEquals("{\"code\":1,\"a\":1,\"b\":2,\"x\":3,\"y\":4}", json);
    }

    @Test
    void readsFlattenedMapAndObject() {
        JsonMapper mapper = JsonMapper.builder().build();
        Envelope envelope = mapper.fromJson("{\"code\":1,\"a\":1,\"b\":2,\"x\":3,\"y\":4}", Envelope.class);

        assertEquals(1, envelope.code);
        assertInstanceOf(Point.class, envelope.body);
        assertEquals(3, envelope.body.x);
        assertEquals(4, envelope.body.y);
        assertEquals(2, envelope.ext.size());
        assertEquals(1L, envelope.ext.get("a"));
        assertEquals(2L, envelope.ext.get("b"));
    }

    @Test
    void flattensGenericPayloadRoundTrip() {
        JsonMapper mapper = JsonMapper.builder().build();
        Msg<Point> msg = new Msg<>();
        msg.code = 1;
        msg.ext = new LinkedHashMap<>();
        msg.ext.put("a", 1);
        msg.payload = new Point();
        msg.payload.x = 2;
        msg.payload.y = 3;

        String json = mapper.toJson(msg);
        assertEquals("{\"code\":1,\"a\":1,\"x\":2,\"y\":3}", json);

        Msg<Point> decoded = mapper.fromJson(json, new TypeRef<Msg<Point>>() {
        });
        assertEquals(1, decoded.code);
        assertInstanceOf(Point.class, decoded.payload);
        assertEquals(2, decoded.payload.x);
        assertEquals(3, decoded.payload.y);
        assertEquals(1L, decoded.ext.get("a"));
    }

    @Test
    void prefixDisambiguatesCollidingFields() {
        JsonMapper mapper = JsonMapper.builder().build();
        TwoPoints points = new TwoPoints();
        points.first = new Point();
        points.first.x = 1;
        points.first.y = 2;
        points.second = new Point();
        points.second.x = 3;
        points.second.y = 4;

        String json = mapper.toJson(points);
        assertEquals("{\"a_x\":1,\"a_y\":2,\"b_x\":3,\"b_y\":4}", json);

        TwoPoints decoded = mapper.fromJson(json, TwoPoints.class);
        assertEquals(1, decoded.first.x);
        assertEquals(2, decoded.first.y);
        assertEquals(3, decoded.second.x);
        assertEquals(4, decoded.second.y);
    }

    @Test
    void nullFlattenedFieldsAreOmitted() {
        JsonMapper mapper = JsonMapper.builder().build();
        Envelope envelope = new Envelope();
        envelope.code = 5;

        String json = mapper.toJson(envelope);
        assertEquals("{\"code\":5}", json);

        Envelope decoded = mapper.fromJson(json, Envelope.class);
        assertEquals(5, decoded.code);
        assertNull(decoded.body);
        assertEquals(0, decoded.ext.size());
    }
}

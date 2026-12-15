package org.byteora.kyra.json;

import org.byteora.kyra.core.TypeRef;
import org.byteora.kyra.core.annotation.Alias;
import org.byteora.kyra.core.annotation.Reflect;
import org.byteora.kyra.core.runtime.FieldInfo;
import org.byteora.kyra.core.runtime.Reflector;
import org.byteora.kyra.core.runtime.ReflectorRegistry;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class JsonFieldBindingTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Reflect
    public static class Bean {
        @Alias("label") public String name;
    }

    @Reflect
    public record Named(@Alias("label") String name) {}

    @Reflect
    public static final class Hybrid {
        @Alias("qty") public final Number count;
        public String note;

        public Hybrid(int count) {
            this.count = count;
        }
    }

    @Test
    void constructorParametersDetermineReadTypesButNotWriteTypes() {
        Hybrid row = mapper.fromJson("{\"qty\":17,\"note\":\"ok\"}", Hybrid.class);
        assertEquals(17, row.count);
        assertEquals("ok", row.note);
        assertEquals(17, mapper.fromBytes(mapper.toBytes(row), Hybrid.class).count);
        assertEquals(0, mapper.fromJson("{\"count\":null}", Hybrid.class).count);
        assertEquals(0, mapper.fromJson("{}", Hybrid.class).count);
        JsonException ex = assertThrows(JsonException.class,
                () -> mapper.fromJson("{\"qty\":2147483648}", Hybrid.class));
        assertTrue(ex.getMessage().contains("Hybrid.qty"));
    }

    @Reflect(annotationMetadata = true)
    public static class Container {
        @Flatten(prefix = "child_") public Named child;
    }

    @Reflect
    public static class Ambiguous {
        @Alias("name") public String first;
        public String name;
    }

    @Test
    void rejectsMultipleInputsForTheSamePropertyRegardlessOfOrderAndNulls() {
        for (String json : List.of("{\"name\":null,\"label\":\"B\"}", "{\"label\":\"B\",\"name\":\"A\"}")) {
            assertThrows(JsonException.class, () -> mapper.fromJson(json, Bean.class));
            assertThrows(JsonException.class, () -> mapper.fromBytes(json.getBytes(StandardCharsets.UTF_8), Named.class));
            byte[] nested = json.replace("\"name\"", "\"child_name\"")
                    .replace("\"label\"", "\"child_label\"").getBytes(StandardCharsets.UTF_8);
            assertThrows(JsonException.class, () -> mapper.readFrom(new ByteArrayInputStream(nested), Container.class));
        }
        assertEquals("A", mapper.fromJson("{\"name\":\"A\"}", Bean.class).name);
        assertEquals(new Named("B"), mapper.fromJson("{\"label\":\"B\"}", Named.class));
        assertThrows(JsonException.class, () -> mapper.fromJson("{\"name\":\"A\"}", Ambiguous.class));
        assertThrows(JsonException.class, () -> mapper.toJson(new Ambiguous()));
    }

    @Reflect
    public record Replaceable(int value) {}

    @Test
    @SuppressWarnings("unchecked")
    void cachedPlansFollowReflectorReplacementAndRestoration() {
        Reflector<Replaceable> original = ReflectorRegistry.get(Replaceable.class);
        Replaceable item = new Replaceable(42);
        assertEquals("{\"value\":42}", mapper.toJson(item));
        Reflector<Replaceable> replacement = (Reflector<Replaceable>) Proxy.newProxyInstance(
                Replaceable.class.getClassLoader(), new Class<?>[]{Reflector.class}, (proxy, method, args) -> {
                    Object result = method.invoke(original, args);
                    if (result instanceof FieldInfo field) {
                        return new FieldInfo(field.name(), field.type(), field.modifiers(), "updated", field.annotations());
                    }
                    return result;
                });
        try {
            ReflectorRegistry.register(Replaceable.class, replacement);
            assertEquals(List.of(item), mapper.fromJson("[{\"updated\":42}]", new TypeRef<List<Replaceable>>() {}));
            assertEquals("{\"updated\":42}", mapper.toJson(item));
        } finally {
            ReflectorRegistry.register(Replaceable.class, original);
        }
        assertEquals("{\"value\":42}", mapper.toJson(item));
    }
}

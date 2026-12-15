package org.byteora.kyra.json;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.util.JsonRecyclerPools;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

final class DefaultJsonMapper implements JsonMapper {
    private final JsonValueReader reader;
    private final JsonValueWriter writer;

    private DefaultJsonMapper(List<JsonTypeHandler<?>> handlers, boolean failOnUnknownProperties, boolean includeNulls) {
        // A thread-local recycler pool avoids the concurrent-deque pool's per-call acquire/release
        // contention (visible in profiling) when a mapper is reused across many calls on a thread.
        JsonFactory jsonFactory = JsonFactory.builder()
                .recyclerPool(JsonRecyclerPools.threadLocalPool())
                // The framework owns both HTTP streams.
                .disable(StreamReadFeature.AUTO_CLOSE_SOURCE)
                .disable(StreamWriteFeature.AUTO_CLOSE_TARGET)
                .enable(StreamWriteFeature.STRICT_DUPLICATE_DETECTION)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .enable(StreamWriteFeature.USE_FAST_DOUBLE_WRITER)
                .build();
        JsonMetadata metadata = new JsonMetadata(handlers);
        reader = new JsonValueReader(jsonFactory, metadata, failOnUnknownProperties);
        writer = new JsonValueWriter(jsonFactory, metadata, includeNulls);
    }

    @Override
    public String toJson(Object value) {
        return writer.toJson(value);
    }

    @Override
    public byte[] toBytes(Object value) {
        return writer.toBytes(value);
    }

    @Override
    public void writeTo(OutputStream out, Object value) {
        writer.writeTo(out, value);
    }

    @Override
    public <T> T fromJson(String json, Class<T> type) {
        return fromJson(json, (Type) type);
    }

    @Override
    public <T> T fromJson(String json, Type type) {
        return reader.fromJson(json, type);
    }

    @Override
    public <T> T fromBytes(byte[] json, Class<T> type) {
        return fromBytes(json, (Type) type);
    }

    @Override
    public <T> T fromBytes(byte[] json, Type type) {
        return reader.fromBytes(json, type);
    }

    @Override
    public <T> T readFrom(InputStream in, Type type) throws IOException {
        return reader.readFrom(in, type);
    }

    static final class Builder implements JsonMapper.Builder {
        private final List<JsonTypeHandler<?>> handlers = new ArrayList<>();
        private boolean failOnUnknownProperties;
        private boolean includeNulls = false;

        @Override
        public Builder register(JsonTypeHandler<?> handler) {
            handlers.add(handler);
            return this;
        }

        @Override
        public Builder failOnUnknownProperties(boolean failOnUnknownProperties) {
            this.failOnUnknownProperties = failOnUnknownProperties;
            return this;
        }

        @Override
        public Builder includeNulls(boolean includeNulls) {
            this.includeNulls = includeNulls;
            return this;
        }

        @Override
        public JsonMapper build() {
            return new DefaultJsonMapper(handlers, failOnUnknownProperties, includeNulls);
        }
    }
}

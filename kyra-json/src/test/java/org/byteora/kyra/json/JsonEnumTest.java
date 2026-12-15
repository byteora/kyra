package org.byteora.kyra.json;

import org.byteora.kyra.core.IEnum;
import org.byteora.kyra.core.annotation.Reflect;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

public class JsonEnumTest {

    enum Matrix implements IEnum<int[][]> {
        ROW;
        @Override public int[][] getValue() { return new int[][]{{1, 2}}; }
    }

    enum Groups implements IEnum<List<Integer>[]> {
        ROW;
        @Override
        @SuppressWarnings("unchecked")
        public List<Integer>[] getValue() {
            return (List<Integer>[]) new List<?>[]{List.of(1, 2)};
        }
    }

    @Test
    void arrayCodesMatchByContentsIncludingNestedPrimitiveArrays() {
        JsonMapper mapper = JsonMapper.builder().build();
        assertSame(Matrix.ROW, mapper.fromJson(mapper.toJson(Matrix.ROW), Matrix.class));
        assertThrows(JsonException.class, () -> mapper.fromJson("[[2,1]]", Matrix.class));
    }

    @Test
    void genericArrayCodesRetainTheirElementType() {
        JsonMapper mapper = JsonMapper.builder().build();
        assertSame(Groups.ROW, mapper.fromBytes(mapper.toBytes(Groups.ROW), Groups.class));
    }

    interface GroupCode<T> extends IEnum<List<T>> {}

    enum Group implements GroupCode<Integer> {
        PAIR;

        @Override
        public List<Integer> getValue() {
            return List.of(1, 2);
        }
    }

    @Test
    void inheritedEnumValueRetainsItsCollectionElementType() {
        JsonMapper mapper = JsonMapper.builder().build();
        assertEquals("[1,2]", mapper.toJson(Group.PAIR));
        assertSame(Group.PAIR, mapper.fromJson("[1,2]", Group.class));
        assertSame(Group.PAIR, mapper.fromBytes(mapper.toBytes(Group.PAIR), Group.class));
    }

    public enum Status implements IEnum<Integer> {
        ON(1), OFF(0);

        private final int code;

        Status(int code) {
            this.code = code;
        }

        @Override
        public Integer getValue() {
            return code;
        }
    }

    public enum Level implements IEnum<String> {
        LOW("low"), HIGH("high");

        private final String tag;

        Level(String tag) {
            this.tag = tag;
        }

        @Override
        public String getValue() {
            return tag;
        }
    }

    @Reflect
    public static final class Holder {
        public Status status;
        public Level level;
    }

    @Test
    void serializesEnumUsingGetValue() {
        JsonMapper mapper = JsonMapper.builder().build();
        assertEquals("1", mapper.toJson(Status.ON));
        assertEquals("0", mapper.toJson(Status.OFF));
        assertEquals("\"high\"", mapper.toJson(Level.HIGH));
    }

    @Test
    void deserializesEnumUsingParse() {
        JsonMapper mapper = JsonMapper.builder().build();
        assertSame(Status.ON, mapper.fromJson("1", Status.class));
        assertSame(Status.OFF, mapper.fromJson("0", Status.class));
        assertSame(Level.LOW, mapper.fromJson("\"low\"", Level.class));
    }

    @Test
    void roundTripsEnumFields() {
        JsonMapper mapper = JsonMapper.builder().build();
        Holder holder = new Holder();
        holder.status = Status.ON;
        holder.level = Level.HIGH;

        String json = mapper.toJson(holder);
        assertEquals("{\"status\":1,\"level\":\"high\"}", json);

        Holder decoded = mapper.fromJson(json, Holder.class);
        assertSame(Status.ON, decoded.status);
        assertSame(Level.HIGH, decoded.level);
    }

    @Test
    void throwsWhenNoConstantMatches() {
        JsonMapper mapper = JsonMapper.builder().build();
        assertThrows(JsonException.class, () -> mapper.fromJson("9", Status.class));
    }
}

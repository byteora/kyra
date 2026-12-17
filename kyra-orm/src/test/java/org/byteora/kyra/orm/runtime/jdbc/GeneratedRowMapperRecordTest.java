package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.core.annotation.Alias;
import org.byteora.kyra.core.annotation.Reflect;
import org.byteora.kyra.core.runtime.GeneratedReflectors;
import org.byteora.kyra.orm.runtime.SqlExecutorException;
import org.byteora.kyra.orm.runtime.TypeConverter;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class GeneratedRowMapperRecordTest {
    @Test
    void shouldInstantiateRecordWithoutSetterAccess() throws Exception {
        GeneratedRowMapper<PairRecord> rowMapper = new GeneratedRowMapper<>(PairRecord.class, GeneratedReflectors.load(PairRecord.class), new TypeConverter());

        PairRecord pair = rowMapper.mapRow(resultSet(new String[]{"key", "value"}, new Object[]{"day1", 12L}));

        assertEquals("day1", pair.key());
        assertEquals(12L, pair.value());
    }

    @Test
    void shouldInstantiatePojoWithConstructorAndSetterMix() throws Exception {
        GeneratedRowMapper<HybridUser> rowMapper = new GeneratedRowMapper<>(HybridUser.class, GeneratedReflectors.load(HybridUser.class), new TypeConverter());

        HybridUser user = rowMapper.mapRow(resultSet(new String[]{"id", "age", "display_name"}, new Object[]{"u1", 18, "neo"}));

        assertEquals("u1", user.getId());
        assertEquals(18, user.getAge());
        assertEquals("neo", user.getDisplayName());
    }

    @Test
    void shouldMapSnakeCaseColumnToCamelCaseFieldWithoutAlias() throws Exception {
        GeneratedRowMapper<PlainUser> rowMapper = new GeneratedRowMapper<>(PlainUser.class, GeneratedReflectors.load(PlainUser.class), new TypeConverter());

        PlainUser user = rowMapper.mapRow(resultSet(new String[]{"user_id", "first_name"}, new Object[]{"42", "ada"}));

        assertEquals("42", user.getUserId());
        assertEquals("ada", user.getFirstName());
    }

    @Test
    void acronymFieldsMatchASingleSnakeSegment() throws Exception {
        GeneratedRowMapper<AcronymUser> rowMapper = new GeneratedRowMapper<>(AcronymUser.class,
                GeneratedReflectors.load(AcronymUser.class), new TypeConverter());

        AcronymUser user = rowMapper.mapRow(resultSet(
                new String[]{"user_id", "http_status", "url_value"},
                new Object[]{"42", "200", "https://example.test"}));

        assertEquals("42", user.getUserID());
        assertEquals("200", user.getHTTPStatus());
        assertEquals("https://example.test", user.getURLValue());
    }

    @Test
    void aliasCannotClaimAnotherFieldsColumn() {
        SqlExecutorException failure = assertThrows(SqlExecutorException.class, () -> new GeneratedRowMapper<>(
                AliasClash.class, GeneratedReflectors.load(AliasClash.class), new TypeConverter()));
        assertTrue(failure.getMessage().contains("id"), failure::getMessage);

        failure = assertThrows(SqlExecutorException.class, () -> new GeneratedRowMapper<>(
                SnakeAliasClash.class, GeneratedReflectors.load(SnakeAliasClash.class), new TypeConverter()));
        assertTrue(failure.getMessage().contains("user_id"), failure::getMessage);

        failure = assertThrows(SqlExecutorException.class, () -> new GeneratedRowMapper<>(
                CaseAliasClash.class, GeneratedReflectors.load(CaseAliasClash.class), new TypeConverter()));
        assertTrue(failure.getMessage().contains("id"), failure::getMessage);
    }

    @Test
    void exactFieldNameWinsRegardlessOfColumnOrder() throws Exception {
        GeneratedRowMapper<PlainUser> plain = new GeneratedRowMapper<>(
                PlainUser.class, GeneratedReflectors.load(PlainUser.class), new TypeConverter());
        PlainUser user = plain.mapRow(resultSet(
                new String[]{"user_id", "firstName", "USERID", "userId", "first_name"},
                new Object[]{"42", "ada", "55", "99", "other"}));
        assertEquals("99", user.getUserId());
        assertEquals("ada", user.getFirstName());
    }

    @Test
    void caseFoldedFieldNameBeatsSnakeCase() throws Exception {
        GeneratedRowMapper<PlainUser> mapper = new GeneratedRowMapper<>(
                PlainUser.class, GeneratedReflectors.load(PlainUser.class), new TypeConverter());
        PlainUser user = mapper.mapRow(resultSet(
                new String[]{"USER_ID", "USERID", "USERID"}, new Object[]{"42", "55", "99"}));
        assertEquals("55", user.getUserId());
    }

    @Test
    void firstColumnWinsAmongEquallyRankedMatches() throws Exception {
        for (String[] labels : new String[][]{{"userId", "userId"}, {"user_id", "USER_ID"}}) {
            GeneratedRowMapper<PlainUser> mapper = new GeneratedRowMapper<>(
                    PlainUser.class, GeneratedReflectors.load(PlainUser.class), new TypeConverter());
            PlainUser user = mapper.mapRow(resultSet(labels, new Object[]{"42", "99"}));
            assertEquals("42", user.getUserId());
        }
    }

    @Test
    void onlyTheFirstExactAliasMatches() throws Exception {
        GeneratedRowMapper<HybridUser> mapper = new GeneratedRowMapper<>(
                HybridUser.class, GeneratedReflectors.load(HybridUser.class), new TypeConverter());
        HybridUser user = mapper.mapRow(resultSet(
                new String[]{"displayName", "DISPLAY_NAME", "display_name", "display_name", "id"},
                new Object[]{"field", "wrong case", "first", "second", "u1"}));
        assertEquals("first", user.getDisplayName());
        assertEquals("u1", user.getId());
    }

    @Test
    void missingAliasDoesNotFallBackToFieldNameSnakeCaseOrDifferentCase() throws Exception {
        GeneratedRowMapper<AliasedUser> mapper = new GeneratedRowMapper<>(
                AliasedUser.class, GeneratedReflectors.load(AliasedUser.class), new TypeConverter());
        AliasedUser user = mapper.mapRow(resultSet(
                new String[]{"userId", "user_id", "EXTERNAL_ID", "external_id"},
                new Object[]{"field", "snake", "upper", "lower"}));
        assertNull(user.userId());
    }

    @Test
    void shouldMapUppercasedColumnLabelsCaseInsensitively() throws Exception {
        GeneratedRowMapper<PlainUser> rowMapper = new GeneratedRowMapper<>(PlainUser.class, GeneratedReflectors.load(PlainUser.class), new TypeConverter());

        PlainUser user = rowMapper.mapRow(resultSet(new String[]{"USER_ID", "FIRST_NAME"}, new Object[]{"7", "grace"}));

        assertEquals("7", user.getUserId());
        assertEquals("grace", user.getFirstName());
    }

    @Test
    void shouldReuseColumnPlanAcrossRows() throws Exception {
        GeneratedRowMapper<PlainUser> rowMapper = new GeneratedRowMapper<>(PlainUser.class, GeneratedReflectors.load(PlainUser.class), new TypeConverter());
        int[] metadataCalls = new int[1];

        ResultSet rs = recordingResultSet(new String[]{"user_id", "first_name"}, new Object[]{"1", "alpha"}, metadataCalls);
        PlainUser row1 = rowMapper.mapRow(rs);
        PlainUser row2 = rowMapper.mapRow(rs);

        assertEquals("1", row1.getUserId());
        assertEquals("alpha", row1.getFirstName());
        assertEquals("1", row2.getUserId());
        assertEquals(1, metadataCalls[0], "column plan should be cached after the first row");
    }

    private ResultSet resultSet(String[] columns, Object[] values) {
        return recordingResultSet(columns, values, new int[1]);
    }

    private ResultSet recordingResultSet(String[] columns, Object[] values, int[] metadataCalls) {
        boolean[] lastWasNull = new boolean[1];
        ResultSetMetaData metaData = (ResultSetMetaData) Proxy.newProxyInstance(
                ResultSetMetaData.class.getClassLoader(),
                new Class[]{ResultSetMetaData.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getColumnCount" -> columns.length;
                    case "getColumnLabel" -> columns[(Integer) args[0] - 1];
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
        return (ResultSet) Proxy.newProxyInstance(
                ResultSet.class.getClassLoader(),
                new Class[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMetaData" -> {
                        metadataCalls[0]++;
                        yield metaData;
                    }
                    case "getObject" -> {
                        Object value = values[(Integer) args[0] - 1];
                        lastWasNull[0] = value == null;
                        yield value;
                    }
                    case "getString" -> {
                        Object value = values[(Integer) args[0] - 1];
                        lastWasNull[0] = value == null;
                        yield value == null ? null : String.valueOf(value);
                    }
                    case "getInt" -> {
                        Object value = values[(Integer) args[0] - 1];
                        lastWasNull[0] = value == null;
                        yield value == null ? 0 : ((Number) value).intValue();
                    }
                    case "getLong" -> {
                        Object value = values[(Integer) args[0] - 1];
                        lastWasNull[0] = value == null;
                        yield value == null ? 0L : ((Number) value).longValue();
                    }
                    case "wasNull" -> lastWasNull[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }

    @Reflect
    public record PairRecord(String key, Long value) {
    }

    @Reflect
    public record AliasedUser(@Alias("External_ID") String userId) {}

    @Reflect
    public static final class HybridUser {
        private final String id;
        private Integer age;
        @Alias("display_name")
        private String displayName;

        public HybridUser(String id) {
            this.id = id;
        }

        public String getId() {
            return id;
        }

        public Integer getAge() {
            return age;
        }

        public void setAge(Integer age) {
            this.age = age;
        }

        public String getDisplayName() {
            return displayName;
        }

        public void setDisplayName(String displayName) {
            this.displayName = displayName;
        }
    }

    /** Plain POJO that deliberately has no {@code @Alias} annotations so snake↔camel mapping is exercised. */
    @Reflect
    public static final class PlainUser {
        private String userId;
        private String firstName;

        public String getUserId() {
            return userId;
        }

        public void setUserId(String userId) {
            this.userId = userId;
        }

        public String getFirstName() {
            return firstName;
        }

        public void setFirstName(String firstName) {
            this.firstName = firstName;
        }
    }

    @Reflect
    public static final class AcronymUser {
        private String userID;
        private String HTTPStatus;
        private String URLValue;

        public String getUserID() {
            return userID;
        }

        public void setUserID(String userID) {
            this.userID = userID;
        }

        public String getHTTPStatus() {
            return HTTPStatus;
        }

        public void setHTTPStatus(String HTTPStatus) {
            this.HTTPStatus = HTTPStatus;
        }

        public String getURLValue() {
            return URLValue;
        }

        public void setURLValue(String URLValue) {
            this.URLValue = URLValue;
        }
    }

    @Reflect
    public static final class AliasClash {
        private String id;
        @Alias("id")
        private String code;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }
    }

    @Reflect
    public static final class SnakeAliasClash {
        private String userId;
        @Alias("user_id")
        private String externalId;

        public String getUserId() {
            return userId;
        }

        public void setUserId(String userId) {
            this.userId = userId;
        }

        public String getExternalId() {
            return externalId;
        }

        public void setExternalId(String externalId) {
            this.externalId = externalId;
        }
    }

    @Reflect
    public static final class CaseAliasClash {
        private String id;
        @Alias("ID")
        private String code;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getCode() {
            return code;
        }

        public void setCode(String code) {
            this.code = code;
        }
    }
}

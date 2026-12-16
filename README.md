# kyra

**English** | [简体中文](README_zh.md)

> A lightweight, MyBatis-style toolkit for Java that brings together XML SQL readability, a type-safe Wrapper DSL, compile-time code generation, and **zero runtime reflection**.

`kyra` is a modular framework. Beyond the SQL/ORM core it also ships a reflection-free JSON databind and a dependency-free `.xlsx` engine, plus first-class Spring Boot and Quarkus integrations. All metadata (`Reflector`, `Table`, mapper implementations) is generated at compile time, so there is no runtime classpath scanning or reflective access on the hot path.

### Highlights

- **Compile-time code generation** — `@Reflect` / `@KyraScan` generate `XxxReflector`, `XxxTable`, and `XxxMapperImpl`; no runtime reflection.
- **MyBatis-style XML mappers** — `select / insert / update / delete` with dynamic `where / if / foreach` tags and `#{...}` parameter binding.
- **Type-safe Wrapper DSL** — fluent conditions, joins, grouping, aliases, and pagination.
- **Generic CRUD** — `BaseMapper` and an injected or explicitly constructed `DSLContext` cover everyday operations without writing SQL.
- **Reflection-free JSON** — `kyra-json` databinds through the generated `Reflector`, using Jackson core only for tokens.
- **Dependency-free Excel** — `kyra-excel` reads and writes `.xlsx` with a fluent API and no third-party dependencies.
- **Framework integrations** — auto-configuration for Spring Boot and Quarkus.
- **Pluggable SQL dialects** — MySQL, MariaDB, PostgreSQL, SQLite, Oracle, SQL Server, and H2 out of the box.

### Modules

| Module | Artifact | Description |
| --- | --- | --- |
| Version alignment | `kyra-bom` | Constraints for runtime, processor and integration modules; no runtime dependencies |
| Core runtime | `kyra-core` | `@Reflect`, `Reflector`, `ReflectorRegistry`, shared runtime |
| ORM | `kyra-orm` | SQL execution, `DSLContext`, `BaseMapper`, Wrapper DSL, dialect SPI |
| JSON | `kyra-json` | Reflection-free JSON databind |
| Excel | `kyra-excel` | Dependency-free `.xlsx` read/write engine |
| Reflect processor | `kyra-processor` | Generates `Reflector` and JSON installers |
| ORM processor | `kyra-orm-processor` | Generates `Table`, `MapperImpl`, and ORM installers |
| Spring Boot | `kyra-spring-boot` | Spring Boot auto-configuration |
| Quarkus | `kyra-quarkus` | Quarkus extension |
| Example | `simple` | Runnable sample module and JMH benchmarks |

## Table of Contents

- [Requirements](#requirements)
- [Quick Start](#quick-start)
  - [Dependencies](#1-dependencies)
  - [Scan Entry Point](#2-scan-entry-point)
  - [Entity and Reflector](#3-entity-and-reflector)
  - [Reflect Levels](#4-reflect-levels)
  - [JSON](#5-json)
  - [Mapper Interface](#6-mapper-interface)
  - [XML Mapper](#7-xml-mapper)
- [Runtime Usage](#runtime-usage)
- [Query API](#query-api)
- [`BaseMapper` Capabilities](#basemapper-capabilities)
- [`@MapperCapability`](#mappercapability)
- [SQL Dialect SPI](#sql-dialect-spi)
- [Excel](#excel)
- [Spring Boot Integration](#spring-boot-integration)
- [Quarkus Integration](#quarkus-integration)
- [Building & Testing](#building--testing)
- [Benchmarks](#benchmarks)
- [License](#license)

## Requirements

- JDK 21
- Gradle (the repository ships a Gradle Wrapper)

## Quick Start

### 1. Dependencies

Starting with 1.3.0, import the BOM on both the runtime and annotation processor configurations.
`$latest` below denotes the same Kyra version throughout. Explicitly versioned coordinates still work.

```kotlin
val latest = "1.3.0"
dependencies {
    implementation(platform("org.byteora:kyra-bom:$latest"))
    annotationProcessor(platform("org.byteora:kyra-bom:$latest"))
    implementation("org.byteora:kyra-orm")
    annotationProcessor("org.byteora:kyra-orm-processor")
}
```

Within this multi-module repo you can also depend on project modules directly:

```kotlin
dependencies {
    implementation(project(":kyra-orm"))
    annotationProcessor(project(":kyra-orm-processor"))
}
```

For both dependency setups, declare mapper XML as a compilation input so XML-only changes regenerate mappers:

```kotlin
tasks.withType<JavaCompile>().configureEach {
    inputs.files(fileTree("src/main/resources/mapper") { include("**/*.xml") })
        .withPropertyName("kyraMapperXml").withPathSensitivity(PathSensitivity.RELATIVE)
    options.compilerArgs.add("-Akyra.mapper=${project.projectDir}/src/main/resources/mapper")
    options.compilerArgs.add("-Akyra.module=${project.name}")
}
```

If you only need Reflectors without the ORM/SQL runtime, use the standalone Reflector module:

```kotlin
dependencies {
    implementation("org.byteora:kyra-core:$latest")
    annotationProcessor("org.byteora:kyra-processor:$latest")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Akyra.module=${project.name}")
}
```

### 2. Scan Entry Point

```java
package com.example.simple.config;

import org.byteora.kyra.orm.annotation.KyraScan;

@KyraScan(
        tables = {"com.example.simple.entity"},
        mapper = {"com.example.simple.mapper"}
)
public class KyraSimpleConfig {
}
```

### 3. Entity and Reflector

```java
package com.example.simple.entity;

import org.byteora.kyra.core.annotation.Reflect;

@Reflect
@Getter
@Setter
public class User {
    private Long id;
    private String name;
    private Integer age;
}
```

After compilation, the following are generated:

- `UserMapperImpl`
- `UserTable`
- `UserReflector`

### 4. Reflect Levels

`@Reflect` supports two metadata levels:

- `ReflectMetadataLevel.BASIC` — field access and basic metadata
- `ReflectMetadataLevel.METHOD` — additionally generates method metadata and method dispatch

Example:

```java
@Reflect(metadata = ReflectMetadataLevel.METHOD, annotationMetadata = true)
public class User {
}
```

Runtime access:

```java
Reflector<User> reflector = ReflectorRegistry.get(User.class);
User user = reflector.newInstance();
reflector.set(user, "name", "Alice");
Object value = reflector.get(user, "name");
```

### 5. JSON

`kyra-json` provides JSON databind built on `kyra-core` `Reflector`. Object creation, field reads, and writes go through `ReflectorRegistry`; Jackson core handles JSON tokens only.

```kotlin
dependencies {
    implementation("org.byteora:kyra-json:$latest")
    annotationProcessor("org.byteora:kyra-processor:$latest")
}
```

At compile time, a per-module `ServiceLoader` installer is generated; at runtime `ReflectorRegistry.get(...)` installs reflectors on demand.

```java
JsonMapper mapper = JsonMapper.builder()
        .register(new MoneyJsonHandler())
        .build();

String json = mapper.toJson(user);
User decoded = mapper.fromJson(json, User.class);
List<User> users = mapper.fromJson(jsonArray, new TypeRef<List<User>>() {});
```

For HTTP or files, use `mapper.readFrom(input, new TypeRef<List<User>>() {})` and
`mapper.writeTo(output, users)`. The built-in mapper parses and writes directly without closing
the caller's streams. Both the Spring Boot and Quarkus adapters use these methods. Numeric lists
are written in one pass without a full-size copy. Reading a `List` still materializes the result.

The built-in mapper rejects duplicate property names on read and write, including collisions after
converting map keys to strings or applying `@Flatten`. Nested prefixes concatenate. On read, named
properties take precedence over the longest matching map prefix. The writer rejects map keys that
would be read into another known property or map, even when the child is null. A null child with
an erased generic type reserves its entire prefix, so use a distinct one (an empty prefix matches all keys).

An `@Alias` property accepts its original name or its alias, but not both in the same object.
After a `ReflectorRegistry` replacement, existing mappers refresh the cached binding on the next use
of that type.

`Number` values decode as `Long`, `BigInteger`, or `BigDecimal`. Reading an overflowing `float` or
`double`, or writing `NaN` or infinity, raises `JsonException`. JDBC `Date` uses a date-only string,
and `Time` uses `HH:mm:ss` or `HH:mm:ss.SSS` and rejects sub-millisecond precision. A `java.util.Date`
field also accepts these two forms and restores the corresponding JDBC subtype. `Timestamp` uses an
ISO-8601 instant.
For a `java.util.Date` target, instants with sub-millisecond precision decode as `java.sql.Timestamp`
to retain nanoseconds. Custom `Number` types without a handler must return a valid JSON number from `toString()`.
`char` and `Character` reject values longer than one Java `char`. An empty string maps to `'\0'`
and `null`, respectively.

Custom type handlers:

```java
final class MoneyJsonHandler implements JsonTypeHandler<Money> {
    @Override
    public boolean supports(Type type) {
        return type == Money.class;
    }

    @Override
    public void write(JsonWriterContext context, Money value) {
        context.write(value.currency() + " " + value.amount());
    }

    @Override
    public Money read(JsonReaderContext context, Type type) {
        String[] parts = context.parser().getValueAsString().split(" ", 2);
        return new Money(new BigDecimal(parts[1]), parts[0]);
    }
}
```

### 6. Mapper Interface

```java
package com.example.simple.mapper;

import com.example.simple.entity.User;
import java.util.List;

public interface UserMapper {
    User selectById(Long id);

    List<User> selectByAgeRange(Integer minAge, Integer maxAge);
}
```

### 7. XML Mapper

`namespace` must match the mapper interface FQCN:

```xml
<mapper namespace="com.example.simple.mapper.UserMapper">
    <select id="selectById">
        select id, name, age
        from users
        where id = #{id}
    </select>

    <select id="selectByAgeRange">
        select id, name, age
        from users
        <where>
            <if test="minAge != null">
                age <![CDATA[ >= ]]> #{minAge}
            </if>
            <if test="maxAge != null">
                and age <![CDATA[ <= ]]> #{maxAge}
            </if>
        </where>
        order by id
    </select>
</mapper>
```

Dynamic SQL expressions support signed numbers, subtraction and scientific notation, for example
`status == -1`, `amount - fee` and `rate >= 1e-4`. Integer arithmetic promotes to `BigInteger`
on `long` overflow. Decimal arithmetic uses `BigDecimal`.
Quoted `}` characters do not end a `${...}` expression. `<where>` and `<set>` skip ordinary SQL
comments, including comments between adjacent terms, and remove every leading `AND` or `OR` and
every trailing comma. Comment-only fragments do not generate clauses or `<foreach>` separators.

## Runtime Usage

### Using the ORM Directly

```java
JdbcDataSource dataSource = new JdbcDataSource();
dataSource.setURL("jdbc:h2:mem:test;MODE=MySQL;DB_CLOSE_DELAY=-1");
dataSource.setUser("sa");
dataSource.setPassword("");

var config = SqlConfiguration.defaults().withWriteBatchSize(512);
var sqlExecutor = new DefaultSqlExecutor(dataSource, config);
DSLContext dsl = new DSLContext(sqlExecutor);
var registry = MapperRegistry.load();
UserMapper userMapper = registry.create(UserMapper.class, sqlExecutor);

User user = userMapper.selectById(1L);
```

`org.byteora.kyra.orm.mapper.MapperRegistry` loads generated `MapperFactory` services from all modules.
Reuse one registry per application and pass the executor when creating a mapper. `factory(UserMapper.class).table()`
returns the registered entity table if present. XML-only mappers need not have one. Direct construction
with `new UserMapperImpl(sqlExecutor)` still works. Merge `META-INF/services` entries in shaded JARs
and perform a clean build after upgrading the processor.

Spring Boot uses generated factories; Quarkus reads `MapperBinding` at build time. `@KyraScan` still
limits registration. Packages with no indexed match fall back to `Impl` discovery. Recompile mixed
legacy and new artifacts under the same package together, or temporarily set `kyra.mapper.legacy-scan=true`
on Spring Boot.

`SqlConfiguration` holds immutable settings with shared service references. Legacy executor setters still
work. Mutable query builders are not thread-safe. Execution snapshots built-in conditions, collections and
ordering, but does not deep-copy custom SQL nodes or bound objects. Interceptors can use `SqlRequest.argCount()`
and `arg(i)` to read arguments and `withArgs(...)` to replace them.

### SQL Debug Logging

`DefaultSqlExecutor` reuses bound JDBC values for `DEBUG` logs without invoking type converters
again. SQL previews are limited to 3 rows per batch, 64 parameters per row and 4096 characters
in total. Long values are truncated and arrays are summarized by type and length. Failures log
the SQL template and original exception.

Spring Boot example:

```yaml
logging:
  level:
    org.byteora.kyra.orm.runtime.jdbc.JdbcSqlLog: DEBUG
```

## Query API

Kyra provides three query layers. Use generated `BaseMapper` methods for entity CRUD, `dsl.from(table)`
for concise entity queries, and `dsl.query(Class/TypeRef)` for projections and fully composed queries.

### 1. `BaseMapper` Entity CRUD

```java
List<User> users = userMapper.list(
        Wrapper.where()
                .where(
                        UserTable.TABLE.age.ge(18),
                        UserTable.TABLE.name.isNotNull()
                )
                .orderBy(order -> order.asc(UserTable.TABLE.id))
);

User user = userMapper.one(UserTable.TABLE.id.eq(1L));
```

`BaseMapper` also provides `count`, `exists`, `page`, `insert`, `updateById`, `update`, and delete
operations. `delete` and `update` reject missing or provably true built-in conditions (e.g. empty
`notIn`). This does not analyze custom SQL or interceptor rewrites. Use
`deleteAll()` or `updateAll(...)` to affect every row. `setAllowsUnqualifiedWrites(true)` restores
the previous behavior.

`dsl.update(table, ...)` and `dsl.delete(table, ...)` use the supplied table and alias. Collection
`insert` and `updateById` preserve iteration order in chunks of up to 512 requests by default;
`setWriteBatchSize` changes the chunk size. The built-in JDBC executor batches only adjacent requests with identical SQL after interception. Each JDBC
`SUCCESS_NO_INFO` counts as one successful statement.
Parameter arrays in the same batch must have equal lengths. Bind an explicit `null` rather
than omitting a position.

**Batching does not start a transaction.** With auto-commit, earlier writes can remain committed
after a later failure. For plain JDBC, explicitly wrap the entire operation in a local transaction:

```java
var executor = new DefaultSqlExecutor(dataSource);
var dsl = new DSLContext(executor);
int rows = executor.inTransaction(() -> dsl.insert(users));
```

The connection must start in auto-commit mode. Work on the same executor and thread commits when
the callback returns and rolls back when an exception escapes. Nested scopes are unsupported.
For Spring and Quarkus adapters, use framework-managed `@Transactional` instead of `inTransaction`.

### 2. `DSLContext.from(table)` Entity Queries

The table supplies the result type, so terminal methods need no `Class` or `TypeRef` argument:

```java
User user = dsl.from(UserTable.TABLE)
        .where(UserTable.TABLE.id.eq(1L))
        .one();
List<User> users = dsl.from(UserTable.TABLE).list();
Page<User> page = dsl.from(UserTable.TABLE).page(1, 10);
long total = dsl.from(UserTable.TABLE).count();
boolean anyAdults = dsl.from(UserTable.TABLE)
        .where(UserTable.TABLE.age.ge(18))
        .exists();
```

`count()` ignores outer `LIMIT`, `OFFSET` and `FETCH` clauses, preserves paging in subqueries,
and counts groups for grouped queries.
`exists()` checks for result rows after the limit and offset. `limit(0)` returns `false`.
An ungrouped `SELECT COUNT(*)` returns a row even when its value is zero, so `exists()` is
`true` in that case. Use `dsl.from(table).where(...).exists()` to check for matching entities.
Do not combine `page()` with `limit()`. The default pager rejects outer paging clauses in XML
or interceptor-generated SQL before executing the query. Use `slice(current, size)` when the total
is unnecessary; its `total` is null. `seek(lastId, size)` reads the next id-ordered batch without a
count query or changing the original query. A null cursor restarts at the first row. Use it only
for a single table with one row per id; use `slice` for joins and groups.
An `IN` or `NOT IN` list longer than 1,000 values is split into `OR` or `AND` groups.
Built-in dialects support 64-bit offsets;
custom paging renderers should bind `PageClause.offsetValue()` directly. Custom SQL generators with their own dialect registry
should expose it via `dialect(DbType)` so pagination and counts use the same dialect.
On H2, wrapped counts for `DISTINCT` and `GROUP BY` allow duplicate output names. For a wildcard
of unknown width, the built-in JDBC executor prepares the unpaged query to obtain its column count
without fetching any rows.

`one()` returns `null` on an empty result and fails as soon as it detects a second row.
Both entity and projection queries support `fetchSize(1000).forEach(handler)`. The built-in JDBC
executor invokes the handler synchronously in result order while the connection is open, without
collecting a `List`. Handler exceptions, including `SQLException`, stop iteration and propagate
unchanged after JDBC resources are released.
Custom `SqlExecutor` implementations must implement `forEach`; there is no `selectList` fallback.

For typed projections such as `TypeRef<Map<String, Long>>`, the JDBC executor converts each column
to the declared value type. A `Number` target retains the driver's numeric type, such as `Long` or
`BigDecimal`. Raw `Map` projections retain driver values. SQL `NULL` maps to the Java
default for primitive types and stays `null` for boxed types.
For `char` and `Character`, non-null values must contain exactly one Java `char`. Longer strings
are rejected instead of being truncated.

`fetchSize` is a positive JDBC hint for `forEach`, not a row limit. Omit it for driver defaults.
Actual cursor fetching depends on the driver: PostgreSQL typically needs a transaction with
auto-commit off, while MySQL Connector/J typically needs `useCursorFetch=true`.
`fetchSize` does not change transaction settings.

### 3. `DSLContext.query(resultType)` Projection Queries

Choose the result type when the query starts; terminal methods need no type argument:

```java
var total = Functions.count().as("total");
var ageGroup = Functions.ifElse(UserTable.TABLE.age.ge(18), "adult", "minor").as("age_group");

List<UserSummary> summaries = dsl.query(UserSummary.class)
        .select(ageGroup, total)
        .from(UserTable.TABLE)
        .groupBy(ageGroup)
        .having(total.ge(2))
        .orderBy(order -> order.desc(total))
        .list();
```

Supported:

- `orderBy(order -> order.desc(total))`
- `orderBy(order -> order.descAlias("total"))`
- `groupBy(ageGroup)`
- `groupByAlias("age_group")`
- `having(total.ge(2))`
- `having(h -> h.geAlias("total", 2))`

### Generic Result Types

Use `TypeRef` when a query row has generic type arguments. `Class` remains the concise option for
ordinary result classes:

```java
List<Pair<String, Long>> totals = dsl.query(new TypeRef<Pair<String, Long>>() {})
        .select(key, Functions.count().as("value"))
        .from(member)
        .groupByAlias("key")
        .list();
```

The ORM carries the captured `Type` through row mapping, so record components such as `K` and `V`
resolve to `String` and `Long` instead of falling back to `Object`.

### Join Shortcuts

```java
var users = UserTable.TABLE;
var manager = UserTable.TABLE.alias("manager");

var query = dsl.query(UserSummary.class)
        .select(users.name, manager.name)
        .from(users)
        .leftJoin(manager, on -> on.eq(users.id, manager.id));
```

Column-to-column comparisons can be written directly:

```java
users.id.eq(manager.id)
users.age.ge(manager.age)
```

## `BaseMapper` Capabilities

The current example covers:

- `one`
- `list`
- `count`
- `insert(T)`
- `insert(List<T>)`
- `updateById(T)`
- `updateById(List<T>)`
- `update(UpdateWrapper<T>)`
- `deleteById`
- `delete(WhereWrapper<T>)`
- `page(Paging, WhereWrapper<T>)`

## `@MapperCapability`

Shared SQL capabilities can be implemented as reusable components and inherited by business mappers via interface extension.

```java
public interface UpdateMapper<T> {
    int updateNameById(Long id, String name);
}

@MapperCapability(UpdateMapper.class)
public class UpdateMapperImpl<T> extends AbstractMapper<T> implements UpdateMapper<T> {
    public UpdateMapperImpl(SqlExecutor sqlExecutor, Class<T> type) {
        super(sqlExecutor, type);
    }

    @Override
    public int updateNameById(Long id, String name) {
        return sqlExecutor.update(
                "update users set name = ? where id = ?",
                new Object[]{name, id}
        );
    }
}
```

Supported capability constructors:

- `(SqlExecutor)`
- `(SqlExecutor, Class<?>)`
- `(SqlExecutor, Table<?>)`

## SQL Dialect SPI

`kyra` provides a dialect SPI for:

- Identifier quoting rules
- Pagination rendering
- query/update/delete/insert renderers
- count rewrite

Core interfaces:

- `SqlDialect`
- `SqlDialectRegistry`
- `IdentifierPolicy`
- `PagingRenderer`
- `QueryRenderer`
- `UpdateRenderer`
- `DeleteRenderer`
- `InsertRenderer`
- `CountQueryRewriter`

Default dialect registry includes:

- MySQL
- MariaDB
- PostgreSQL
- SQLite
- Oracle
- SQL Server
- H2

## Spring Boot Integration

### Dependencies

```kotlin
dependencies {
    implementation("org.byteora:kyra-spring-boot:$latest")
    annotationProcessor("org.byteora:kyra-orm-processor:$latest")
}
```

### Auto-configuration

When a `DataSource` is present, `kyra-spring-boot` automatically provides:

- `SqlExecutor`
- `DSLContext`
- `SqlPagingSupport`
- `SqlGenerator`
- Mapper bean registrar
- If Spring Web is on the classpath: `JsonMapper` and HTTP JSON `HttpMessageConverter` based on `kyra-json`

### Injected Query Entry

```java
@Autowired
DSLContext dsl;

User user = dsl.query(User.class)
        .selectAll()
        .from(UserTable.TABLE)
        .orderBy(order -> order.asc(UserTable.TABLE.id))
        .limit(1)
        .one();
```

For entity queries, prefer the shorter table-first layer:

```java
User user = dsl.from(UserTable.TABLE)
        .where(UserTable.TABLE.id.eq(1L))
        .one();
```

CRUD uses the same instance:

```java
dsl.insert(user);
dsl.updateById(user);
dsl.deleteById(User.class, 1L);
```

## Excel

`kyra-excel` is a dependency-free engine for reading and writing `.xlsx` workbooks. It has no third-party dependencies (only the JDK) and exposes a fluent API with low-memory streaming writes.

### Dependencies

```kotlin
dependencies {
    implementation("org.byteora:kyra-excel:$latest")
}
```

### Writing a Workbook

```java
ExcelWorkbook workbook = KyraExcel.create();
ExcelSheet sheet = workbook.sheet("Report");

sheet.width("A", 18).width("B", 12);

sheet.row(0)
        .height(24)
        .cell(
                Cell.text("Name").style(
                        Style.bold(),
                        Style.fontColor("#FFFFFF"),
                        Style.fillColor("#4472C4"),
                        Style.align(HorizontalAlign.CENTER, VerticalAlign.CENTER),
                        Style.wrapText()),
                Cell.text("Amount"));

sheet.row()
        .cell(
                Cell.text("Book"),
                Cell.currency(19.9D),
                Cell.percent(0.12D),
                Cell.date(LocalDate.of(2026, 5, 20)),
                Cell.formula("SUM(B1:B2)", 19.9D));

sheet.merge("A1:B1");
workbook.save(Path.of("report.xlsx"));
```

### Streaming Large Exports

Use `KyraExcel.stream(...)` for large reports. Rows are written to the xlsx ZIP in bounded 256 KB batches backed by a 64 KB output buffer, so worksheet data does not accumulate with the total row count:

```java
try (StreamingExcelWorkbook workbook = KyraExcel.stream(Path.of("large-report.xlsx"))) {
    StreamingExcelSheet sheet = workbook.sheet("Report")
            .width("A", 12)
            .width("B", 24);

    sheet.row().cell(
            Cell.text("Id").style(Style.bold()),
            Cell.text("Name").style(Style.bold()));

    dsl.from(UserTable.TABLE)
            .orderBy(UserTable.TABLE.id.asc())
            .fetchSize(1000)
            .forEach(user -> sheet.row(
                    Cell.text(user.getId().toString()),
                    Cell.text(user.getName())));
}
```

This example uses `kyra-orm`, but `kyra-excel` has no ORM dependency. Use text for long identifiers
to avoid Excel's numeric rounding. Each sheet holds at most 1,048,576 rows including the header.
Closing the workbook finishes the ZIP and closes the output stream.

Run `bash gradlew :kyra-excel:streamingReportStress` to verify local XML input (72 MiB of whitespace
and one cell), a 1,024-column row of long strings and a million-row report with a 64 MiB heap.
The task requires no database and runs separately from regular tests.

Streaming rows capture styles when cells are appended. Reusing a `Cell` with a different style
does not affect earlier cells. Wide rows feed the buffered encoder in chunks without assembling
the entire row's XML first.

Streaming sheets are forward-only: create sheets sequentially, configure column widths before the first row, and do not modify a row after starting the next one. Styles, widths, row heights, skipped columns, formulas, and merged regions are supported. Memory usage depends primarily on the current row, bounded write batch, styles, and merged regions rather than total row count. Batches are triggered by byte size rather than row count or time, avoiding row-size variance and frequent `flush()` calls. Use `KyraExcel.stream(outputStream)` to write directly to an HTTP response.

### Reading a Workbook

```java
ExcelWorkbook workbook = KyraExcel.open(Path.of("report.xlsx"));
ExcelSheet sheet = workbook.sheet("Report");

Object name = sheet.cell("A1").value();
String numberFormat = sheet.cell("B2").style().numberFormat();
String formula = sheet.cell("E2").formula().orElse(null);
```

For local files, prefer `KyraExcel.open(path)`: it parses XML directly from the required ZIP entries
without buffering a whole worksheet's bytes or loading embedded images. `KyraExcel.read(inputStream)`
accepts any `InputStream` and buffers the decompressed entries first. Both APIs still build XML trees
and the workbook in memory; neither streams rows to the caller. `KyraExcel.readRows(path)` and
`readRows(inputStream)` visit rows directly. A file is parsed from its ZIP entry. A stream stages
XML on disk until relationships are resolved, retaining only worksheet files and discarding images.
Shared strings stay in memory. Return false to stop and use try-with-resources to close the reader.

Worksheet relationships are identified by XML namespace. Workbook relationships also locate shared
strings and styles. Missing worksheet data, invalid shared string indexes and malformed booleans
raise errors. Imported workbooks retain their 1900 or 1904 date system, including for new
`Cell.date` and `Cell.datetime` values. Empty, unstyled placeholders under merged regions do not
allocate `ExcelCell` objects on import. After unmerging, rows occupied only by that merge no longer
affect where `row()` appends. Missing row numbers can be inferred from cell addresses. Duplicate
or conflicting coordinates raise an error.

Saving preserves `hidden` and `veryHidden` worksheets and explicitly hidden rows and columns.
Imported column widths stay stored as ranges. Only the active sheet is selected. If its index is invalid or points to a hidden sheet, the first
visible sheet is selected instead. Import fails for unknown sheet states or if no sheet is visible.

Default reads still return `Long` / `Double` and fall back to strings for integers outside the
`Long` range. For exact numbers, use `KyraExcel.open(path, NumberReadMode.EXACT)` or
`KyraExcel.read(inputStream, NumberReadMode.EXACT)`. Integers become `BigInteger`, decimals and
scientific notation become `BigDecimal`, including cached numeric formula results. Unedited numeric
cells retain their original numbers for saving and `SUM`, even when default reads expose a large
integer as a string. Precision is limited to the stored XLSX value; digits rounded away by other
applications cannot be recovered.

In-memory `sheet()` lookups trim the name and ignore case, returning the existing sheet on a match.
Streaming workbooks only create sheets and reject duplicate names. Both writers preserve control
characters and line endings in cell text and reject `NaN` and infinities as numbers or formula caches.
Creating a `Cell` or assigning a value directly captures mutable numbers such as `AtomicLong` using
their decimal representation.

Import expands shared A1 formulas into independent formulas, shifting relative references and
preserving absolute ones. Saving without data edits retains numeric, text, boolean and error caches.
ISO dates (`t="d"`) are exposed as strings but retain their date type until replaced. Sums involving
these dates or errors are left for Excel to recalculate when their caches are invalidated.
On save, in-memory workbooks can evaluate same-sheet `SUM(A1:B2)` ranges and nested sums.
Running totals in the same column (e.g. `SUM($A$1:A2)` followed by `SUM($A$1:A3)`) reuse the
previous total within that save and add only the new rows. Editing
cell data, adding a sheet, merging or unmerging cells invalidates imported formula caches, including cross-sheet
references. Excel recalculates unsupported formulas and circular references on open. Explicit
`Cell.formula(formula, cachedValue)` values take precedence.
Streaming writers cannot revisit earlier rows, so supply a cached value if one is needed.

### Cell Factories

`Cell` provides typed factories that set both the value and an appropriate number format:

| Factory | Purpose |
| --- | --- |
| `Cell.text(String)` | Text value |
| `Cell.number(Number)` | Raw numeric value |
| `Cell.decimal(value, scale)` | Fixed-scale decimal |
| `Cell.percent(value[, scale])` | Percentage |
| `Cell.currency(value[, symbol[, scale]])` | Currency (defaults to `¥`, 2 decimals) |
| `Cell.date(...)` | Date (`LocalDate` / `OffsetDateTime` / `String`) |
| `Cell.time(...)` | Time (`LocalTime` / `OffsetDateTime` / `String`) |
| `Cell.datetime(...)` | Date-time (`LocalDateTime` / `epochMillis` / `String`) |
| `Cell.formula(formula[, cachedValue])` | Formula cell |
| `Cell.blank()` | Empty placeholder |

### Styling

Compose styles with the `Style` helpers and apply them via `Cell.style(...)` or `ExcelCell.style(...)`:

```java
CellStyle header = CellStyle.builder()
        .font(FontStyle.builder().bold(true).color("#FFFFFF").build())
        .fillColor("#4472C4")
        .horizontalAlignment("center")
        .verticalAlignment("center")
        .wrapText(true)
        .build();

sheet.cell("A1").style(header);
sheet.cell("B2").numberFormat("#,##0.00");
```

Available `Style` shortcuts include `bold()`, `italic()`, `fontColor(...)`, `fillColor(...)`, `numberFormat(...)`, `align(...)`, `center()`, `middle()`, and `wrapText()`.

### Rows, Columns, and Merges

- `sheet.row()` always appends after the last used row, including in a reopened workbook. Use `sheet.row(0)` (first row) or `sheet.row("A3")` (third row) to read or edit existing rows.
- `row.cell(Cell...)` writes cells left-to-right; `row.skip([count])` leaves gaps.
- `sheet.width(col, w)` / `sheet.height(rowIndex, h)` size columns and rows.
- `sheet.merge("A1:B1")` / `sheet.unmerge(...)` manage merged regions. Repeating the same merge
  has no effect. Different regions that share a cell are rejected, including on import.
- Only the top-left value is retained in a merged region. For streaming sheets, declare the merge
  before flushing its first row; rows already written cannot be changed.

## Quarkus Integration

### Dependencies

```kotlin
dependencies {
    implementation("org.byteora:kyra-quarkus:$latest")
    annotationProcessor("org.byteora:kyra-orm-processor:$latest")
}
```

### Auto-configuration

When a `DataSource` is present, `kyra-quarkus` automatically provides:

- `SqlExecutor`
- `DSLContext`
- `SqlPagingSupport`
- `SqlGenerator`
- `JsonMapper`
- Quarkus REST JSON request/response body handling for `application/json` and `application/*+json`
- Mapper bean auto-registration
- `@KyraScan` generates tables/Reflectors and installs them via registry on demand

REST DTOs must have a generated Reflector. Add `@Reflect` to standalone DTOs; entities in an
`@KyraScan(tables = {...})` package are already covered. The provider preserves generic endpoint
types and uses the byte-oriented `JsonMapper` APIs without an intermediate `String`.

The default mapper is a Quarkus `@DefaultBean`, so an application can replace it with a custom CDI
producer:

```java
@Produces
@Singleton
JsonMapper jsonMapper() {
    return JsonMapper.builder()
            .includeNulls(true)
            .register(new MoneyJsonHandler())
            .build();
}
```

### Usage

Same as Spring Boot: describe entity and mapper packages with `@KyraScan`:

```java
@KyraScan(
        tables = {"com.example.quarkus.entity"},
        mapper = {"com.example.quarkus.mapper"}
)
public class KyraQuarkusConfig {
}
```

Generated mappers can be injected via CDI:

```java
@Inject
UserMapper userMapper;
```

`DSLContext` can be injected via CDI:

```java
@Inject
DSLContext dsl;

User user = dsl.from(Tables.get(User.class))
        .limit(1)
        .one();
```

## Building & Testing

Run all tests:

```bash
./gradlew test
```

## Benchmarks

The `simple` module includes JMH benchmarks covering:

- Single-row query `selectById`
- Range query `selectByAgeRange`
- Allocation comparison for `list()` and `forEach()` over the same 1,000 H2 rows
- Single-row insert `insertOne`
- Single-row update `updateById`
- Single-row delete `deleteById`
- Paginated query `page`
- Batch insert `batchInsert(100 rows/batch)`

Benchmark source:

- `simple/src/test/java/com/example/simple/benchmark/SimpleMapperPerformanceBenchmark.java`

Run:

```bash
./gradlew :simple:jmh
```

Isolate the ORM iteration and JSON output paths (`gc.alloc.rate.norm` reports allocated bytes per operation):

```bash
bash gradlew :simple:jmh --args='SimpleMapperPerformanceBenchmark.kyraReadAll.* -prof gc'
bash gradlew :kyra-json:jmh '-PjmhArgs=JsonArrayCollectionBenchmark.kyraIntList.* -prof gc'
```

Compare `Kyra` / `MyBatis-Plus` / `jOOQ` / `Jimmer` only:

```bash
./gradlew :simple:jmh --args "SimpleMapperPerformanceBenchmark.(kyra|myBatisPlus|jooq|jimmer).* -wi 1 -i 3 -w 1s -r 1s -f 1"
```

Notes:

- Default benchmark mode is `Throughput`
- Output unit is `ops/s`
- Database is in-memory `H2`
- Primary comparison: `Kyra`, `MyBatis-Plus`, `jOOQ`, `Jimmer`
- `MyBatis` query baseline code remains in the benchmark class for optional runs
- `updateById` and `deleteById` ensure target rows exist during the benchmark to avoid no-op skew

### Local Results

Test environment:

- JDK `21`
- GraalVM CE `21.0.2`
- `1` thread
- `1` warmup / `3` measurements / `1s` each

#### Four-framework comparison

| Scenario | Kyra (ops/s) | MyBatis-Plus (ops/s) | jOOQ (ops/s) | Jimmer (ops/s) |
| ------------------ | ------------ | -------------------- | ------------ | -------------- |
| `selectById` | 134,580.343 | 64,546.749 | 86,021.502 | 89,088.124 |
| `selectByAgeRange` | 14,783.318 | 1,015.885 | 9,038.434 | 14,553.187 |
| `insertOne` | 148,416.712 | 48,575.187 | 86,434.914 | 66,320.762 |
| `updateById` | 146,268.050 | 33,746.205 | 83,948.316 | 55,267.412 |
| `deleteById` | 115,751.885 | 30,104.550 | 69,977.608 | 115,694.329 |
| `page` | 5,852.455 | 4,127.696 | 5,093.807 | 5,804.739 |
| `batchInsert` | 3,981.074 | 1,411.412 | 1,921.091 | 1,754.450 |

Batch insert throughput at `100 rows/batch`:

- `Kyra`: `398,107 rows/s`
- `MyBatis-Plus`: `141,141 rows/s`
- `jOOQ`: `192,109 rows/s`
- `Jimmer`: `175,445 rows/s`

On this local run, `Kyra` leads on `selectById`, `selectByAgeRange`, `insertOne`, `updateById`, `deleteById`, `page`, and `batchInsert`.

#### Charts

```mermaid
%%{init: {"theme":"base","themeVariables":{"background":"#0f172a","primaryColor":"#2563eb","secondaryColor":"#f97316","tertiaryColor":"#22c55e","primaryTextColor":"#e5e7eb","secondaryTextColor":"#e5e7eb","tertiaryTextColor":"#e5e7eb","lineColor":"#94a3b8","textColor":"#e5e7eb","mainBkg":"#0f172a","fontFamily":"ui-sans-serif"}}}%%
xychart-beta
    title "CRUD Throughput (ops/s)"
    x-axis ["selectById", "insertOne", "updateById", "deleteById"]
    y-axis "ops/s" 0 --> 160000
    bar [134580, 148417, 146268, 115752]
    bar [64547, 48575, 33746, 30105]
    bar [86022, 86435, 83948, 69978]
    bar [89088, 66321, 55267, 115694]
```

```mermaid
%%{init: {"theme":"base","themeVariables":{"background":"#0f172a","primaryColor":"#2563eb","secondaryColor":"#f97316","tertiaryColor":"#22c55e","primaryTextColor":"#e5e7eb","secondaryTextColor":"#e5e7eb","tertiaryTextColor":"#e5e7eb","lineColor":"#94a3b8","textColor":"#e5e7eb","mainBkg":"#0f172a","fontFamily":"ui-sans-serif"}}}%%
xychart-beta
    title "Range / Page / Batch Throughput (ops/s)"
    x-axis ["selectByAgeRange", "page", "batchInsert"]
    y-axis "ops/s" 0 --> 16000
    bar [14783, 5852, 3981]
    bar [1016, 4128, 1411]
    bar [9038, 5094, 1921]
    bar [14553, 5805, 1754]
```

Legend:

- First bar group: `Kyra`
- Second bar group: `MyBatis-Plus`
- Third bar group: `jOOQ`
- Fourth bar group: `Jimmer`

## License

Licensed under the [Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0).


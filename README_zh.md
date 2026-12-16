# kyra

[English](README.md) | **简体中文**

> 一个轻量级、偏 MyBatis 风格的 Java 工具集，融合了 XML SQL 的可读性、类型安全的 Wrapper DSL、编译期代码生成，以及**无运行时反射**。

`kyra` 是一个模块化框架。除了 SQL/ORM 核心，还提供了无反射的 JSON 序列化与零依赖的 `.xlsx` 引擎，并对 Spring Boot 与 Quarkus 提供一流集成。所有元数据（`Reflector`、`Table`、Mapper 实现）均在编译期生成，因此运行时热路径上没有任何类路径扫描或反射访问。

### 特性概览

- **编译期代码生成** —— `@Reflect` / `@KyraScan` 生成 `XxxReflector`、`XxxTable`、`XxxMapperImpl`，运行时无反射。
- **MyBatis 风格 XML Mapper** —— `select / insert / update / delete`，支持 `where / if / foreach` 动态标签与 `#{...}` 参数绑定。
- **类型安全 Wrapper DSL** —— 流式条件、join、分组、别名与分页。
- **通用 CRUD** —— `BaseMapper` 与注入或显式创建的 `DSLContext` 覆盖日常操作，无需手写 SQL。
- **无反射 JSON** —— `kyra-json` 通过生成的 `Reflector` 做 databind，底层只用 Jackson core 处理 token。
- **零依赖 Excel** —— `kyra-excel` 以链式 API 读写 `.xlsx`，并支持低内存流式导出，不引入任何第三方依赖。
- **框架集成** —— Spring Boot 与 Quarkus 自动配置。
- **可插拔 SQL 方言** —— 内置 MySQL、MariaDB、PostgreSQL、SQLite、Oracle、SQL Server、H2。

### 模块一览

| 模块 | 构件 | 说明 |
| --- | --- | --- |
| 版本管理 | `kyra-bom` | 统一运行时、处理器和框架集成版本，不引入运行时依赖 |
| 核心运行时 | `kyra-core` | `@Reflect`、`Reflector`、`ReflectorRegistry`、共享运行时 |
| ORM | `kyra-orm` | SQL 执行、`DSLContext`、`BaseMapper`、Wrapper DSL、方言 SPI |
| JSON | `kyra-json` | 无反射 JSON databind |
| Excel | `kyra-excel` | 零依赖 `.xlsx` 读写引擎 |
| Reflect 处理器 | `kyra-processor` | 生成 `Reflector` 与 JSON installer |
| ORM 处理器 | `kyra-orm-processor` | 生成 `Table`、`MapperImpl` 与 ORM installer |
| Spring Boot | `kyra-spring-boot` | Spring Boot 自动配置 |
| Quarkus | `kyra-quarkus` | Quarkus 扩展 |
| 示例 | `simple` | 可运行示例模块与 JMH 基准 |

## 目录

- [环境要求](#环境要求)
- [快速开始](#快速开始)
  - [依赖](#1-依赖)
  - [扫描入口](#2-扫描入口)
  - [实体与 Reflector](#3-实体与-reflector)
  - [Reflect 分级](#4-reflect-分级)
  - [JSON](#5-json)
  - [Mapper 接口](#6-mapper-接口)
  - [XML Mapper](#7-xml-mapper)
- [运行时使用](#运行时使用)
- [查询 API](#查询-api)
- [`BaseMapper` 通用能力](#basemapper-通用能力)
- [`@MapperCapability`](#mappercapability)
- [SQL Dialect SPI](#sql-dialect-spi)
- [Excel](#excel)
- [Spring Boot 集成](#spring-boot-集成)
- [Quarkus 集成](#quarkus-集成)
- [本地构建与测试](#本地构建与测试)
- [性能测试](#性能测试)
- [License](#license)

## 环境要求

- JDK 21
- Gradle（仓库内置 Gradle Wrapper）

## 快速开始

### 1. 依赖

从 1.3.0 起可用 BOM 统一版本。Gradle 的注解处理器使用独立的依赖配置，因此需要分别导入。
后续示例里的 `$latest` 指相同的 Kyra 版本；也可直接使用带版本的依赖坐标。

```kotlin
val latest = "1.3.0"
dependencies {
    implementation(platform("org.byteora:kyra-bom:$latest"))
    annotationProcessor(platform("org.byteora:kyra-bom:$latest"))
    implementation("org.byteora:kyra-orm")
    annotationProcessor("org.byteora:kyra-orm-processor")
}
```

在当前多模块仓库内也可以直接依赖项目模块：

```kotlin
dependencies {
    implementation(project(":kyra-orm"))
    annotationProcessor(project(":kyra-orm-processor"))
}
```

无论使用项目依赖还是发布的构件，使用 XML 时都要将文件声明为编译输入。只修改 XML 时也会重新生成 Mapper：

```kotlin
tasks.withType<JavaCompile>().configureEach {
    inputs.files(fileTree("src/main/resources/mapper") { include("**/*.xml") })
        .withPropertyName("kyraMapperXml").withPathSensitivity(PathSensitivity.RELATIVE)
    options.compilerArgs.add("-Akyra.mapper=${project.projectDir}/src/main/resources/mapper")
    options.compilerArgs.add("-Akyra.module=${project.name}")
}
```

如果只需要 Reflector，不需要 ORM/SQL 运行时，可以单独依赖公共 Reflector 模块：

```kotlin
dependencies {
    implementation("org.byteora:kyra-core:$latest")
    annotationProcessor("org.byteora:kyra-processor:$latest")
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-Akyra.module=${project.name}")
}
```

### 2. 扫描入口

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

### 3. 实体与 Reflector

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

编译后会生成：

- `UserMapperImpl`
- `UserTable`
- `UserReflector`

### 4. Reflect 分级

`@Reflect` 当前支持两档 metadata：

- `ReflectMetadataLevel.BASIC`
生成字段访问与基础元数据
- `ReflectMetadataLevel.METHOD`
额外生成方法相关元数据与方法调用分发

例如：

```java
@Reflect(metadata = ReflectMetadataLevel.METHOD, annotationMetadata = true)
public class User {
}
```

运行期访问：

```java
Reflector<User> reflector = ReflectorRegistry.get(User.class);
User user = reflector.newInstance();
reflector.set(user, "name", "Alice");
Object value = reflector.get(user, "name");
```

### 5. JSON

`kyra-json` 提供基于 `kyra-core` `Reflector` 的自有 JSON databind。对象实例创建、字段读取和写入都通过 `ReflectorRegistry` 完成，底层只使用 Jackson core 处理 JSON token。

```kotlin
dependencies {
    implementation("org.byteora:kyra-json:$latest")
    annotationProcessor("org.byteora:kyra-processor:$latest")
}
```

编译期会按模块汇总生成一个 `ServiceLoader` installer，运行时 `ReflectorRegistry.get(...)` 会按需安装。

```java
JsonMapper mapper = JsonMapper.builder()
        .register(new MoneyJsonHandler())
        .build();

String json = mapper.toJson(user);
User decoded = mapper.fromJson(json, User.class);
List<User> users = mapper.fromJson(jsonArray, new TypeRef<List<User>>() {});
```

处理 HTTP 或文件时，可用 `mapper.readFrom(input, new TypeRef<List<User>>() {})` 和
`mapper.writeTo(output, users)`。内置映射器直接读写流，不关闭调用方的流。Spring Boot 与
Quarkus 适配器均使用这两个入口。写出数字列表只遍历一次，不复制整份列表；读取 `List` 仍会构建完整的结果集合。

内置映射器读写时均拒绝同一对象内的重复属性名，包括 Map 键转为字符串后重名和 `@Flatten`
展开后重名。嵌套 `@Flatten` 的前缀会拼接；读取时先匹配明确声明的属性，再匹配前缀最长的 Map。
即使子对象为 `null`，写出时也会拒绝回读后会归到其他已知字段或 Map 的键。泛型擦除且子对象为空时，
该子对象会保留其整个前缀（空前缀匹配所有键），请为它设置独立前缀。

带 `@Alias` 的属性接受原名或别名，但不能同时传入两者。替换 `ReflectorRegistry` 中的注册对象后，
已创建的映射器会在下一次使用该类型时更新缓存。

`Number` 按数值读为 `Long`、`BigInteger` 或 `BigDecimal`。读取 `float`、`double` 溢出或写入
`NaN`、正负无穷时抛出 `JsonException`。JDBC `Date` 使用日期字符串，`Time` 使用 `HH:mm:ss`
或 `HH:mm:ss.SSS`，不接受无法精确表示的亚毫秒值；`Timestamp` 使用 ISO-8601 时间戳。
声明为 `java.util.Date` 的字段也能根据日期或时间字符串还原对应的 JDBC `Date` 或 `Time`。
若 ISO 时间戳带有毫秒以下的精度，则以 `java.sql.Timestamp` 保留纳秒，避免回写时丢失精度。
未注册处理器的自定义 `Number` 必须通过 `toString()` 返回一个合法的 JSON 数字。
`char` 和 `Character` 不接受超过一个 Java `char` 的值，空字符串分别读为 `'\0'` 和 `null`。

自定义类型处理器：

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

### 6. Mapper 接口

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

`namespace` 必须对应 Mapper 接口全限定名：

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

动态 SQL 表达式支持带符号的数值、减法和科学计数法，例如 `status == -1`、`amount - fee` 和
`rate >= 1e-4`。整数运算超出 `long` 范围时改用 `BigInteger`，小数按 `BigDecimal` 计算。
`${...}` 表达式中，引号内的 `}` 不会结束表达式。`<where>` 和 `<set>` 会跳过首尾及相邻普通 SQL 注释，
反复移除多余的 `AND`、`OR` 或逗号。只有注释的片段不会生成子句或 `<foreach>` 分隔符。

## 运行时使用

### 直接使用 ORM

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

`org.byteora.kyra.orm.mapper.MapperRegistry` 从各模块生成的 `MapperFactory` 服务加载索引。
建议每个应用复用一个注册表，按需传入执行器创建 Mapper。`factory(UserMapper.class).table()` 在注册了
对应实体表时返回该表，纯 XML Mapper 可以没有实体。直接 `new UserMapperImpl(sqlExecutor)` 仍受支持。
打包合并 JAR 时请合并 `META-INF/services` 文件。升级处理器后先执行一次干净构建。

Spring Boot 使用生成的工厂，Quarkus 构建时读取 `MapperBinding`。`@KyraScan` 仍限制注册范围。
未命中索引的包沿用旧的 `Impl` 发现方式；同一包混用新旧构件时请统一重新编译，Spring Boot
也可临时设置 `kyra.mapper.legacy-scan=true`。

`SqlConfiguration` 是不可变配置快照，策略对象按引用共享。旧的执行器 setter 仍可使用。
查询构造器可变，不要跨线程共享；执行时快照化内置条件、集合与排序，不会深拷贝自定义 SQL 节点和绑定对象。
拦截器可通过 `SqlRequest.argCount()` / `arg(i)` 读取参数，改写请用 `withArgs(...)`。

### SQL Debug 日志

`DefaultSqlExecutor` 的 `DEBUG` 日志复用绑定到 JDBC 的值，不会再次调用类型转换器。
每批最多预览前 3 条，每条最多展示 64 个参数，SQL 预览总长不超过 4096 个字符。
长值会被截断，数组仅显示类型和长度。执行失败时记录 SQL 模板及原始异常。

Spring Boot 示例：

```yaml
logging:
  level:
    org.byteora.kyra.orm.runtime.jdbc.JdbcSqlLog: DEBUG
```

## 查询 API

Kyra 提供三层查询用法：实体 CRUD 使用生成的 `BaseMapper`，简洁实体查询使用
`dsl.from(table)`，投影与完整组合查询使用 `dsl.query(Class/TypeRef)`。

### 1. `BaseMapper` 实体 CRUD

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

`BaseMapper` 还提供 `count`、`exists`、`page`、`insert`、`updateById`、`update`
与删除操作。`delete` 和 `update` 默认拒绝无条件或内置 DSL 可判定为恒真的条件（如空 `notIn`）。
该检查不解析自定义 SQL 或拦截器改写后的 SQL。确认要处理每一行时使用
`deleteAll()` 或 `updateAll(...)`。`DefaultSqlExecutor.setAllowsUnqualifiedWrites(true)` 可恢复旧行为。

`dsl.update(table, ...)` 和 `dsl.delete(table, ...)` 使用传入的表及别名。集合版
`insert` 和 `updateById` 保留迭代顺序，默认每次最多处理 512 条请求，可通过
`setWriteBatchSize` 调整。内置 JDBC 执行器
仅合并拦截后 SQL 相同的相邻请求。驱动返回 `SUCCESS_NO_INFO` 时，每条成功语句按 1 计。
同一批次内的参数数组长度必须一致。空值请显式传入 `null`，不要省略对应位置。

**批量执行不等于事务。** 自动提交时，后续失败不会撤销已提交的写入。纯 JDBC 场景下，
可以显式将多批写入放入同一个事务：

```java
var executor = new DefaultSqlExecutor(dataSource);
var dsl = new DSLContext(executor);
int rows = executor.inTransaction(() -> dsl.insert(users));
```

使用初始开启自动提交的连接。回调在当前线程中通过同一个执行器访问数据库，正常返回时提交，
异常传出时回滚，不支持嵌套。Spring 和 Quarkus 适配器请使用框架的 `@Transactional`，
不调用本地 `inTransaction`。

### 2. `DSLContext.from(table)` 实体查询

结果类型由表提供，因此终端方法不再传入 `Class` 或 `TypeRef`：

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

`count()` 忽略最外层的 `LIMIT`、`OFFSET` 和 `FETCH`，保留子查询中的分页；分组查询统计分组数。
`exists()` 则判断应用 `limit` 和偏移量后是否有结果行。`limit(0)` 返回 `false`；
无分组的 `SELECT COUNT(*)` 即使计数为 0 也返回一行，因此 `exists()` 为 `true`。
要检查有无匹配的实体，请使用 `dsl.from(table).where(...).exists()`。
`page()` 不能与 `limit()` 混用。XML 或拦截器生成的 SQL 已有外层分页时，默认分页器会在查询前报错。
只需要当前页、不需要总数时使用 `slice(current, size)`，返回的 `total` 为 `null`。
`seek(lastId, size)` 按主键向后取下一批，不计数、不修改原查询；传 `null` 从头开始。
仅用于每个主键对应一行的单表查询，连接或分组请使用 `slice`。
超过 1000 个值的 `IN` / `NOT IN` 会拆成由 `OR` 或 `AND` 连接的多段条件。
内置方言支持 64 位分页偏移量。自定义分页渲染器请直接绑定 `PageClause.offsetValue()`；
自定义 `SqlGenerator` 如使用独立方言注册表，应通过 `dialect(DbType)` 返回同一方言，供分页和计数使用。
H2 的 `DISTINCT`、`GROUP BY` 等包装计数允许投影中出现同名列。内置 JDBC 执行器仅在无法确定
通配符展开列数时预编译原查询以获取列数，不读取数据行。

`one()` 没有结果时返回 `null`，检测到第二行即抛出异常。实体与投影查询均支持
`fetchSize(1000).forEach(handler)`：内置 JDBC 执行器在连接打开期间按顺序同步回调，不收集
`List`。回调抛出异常时停止迭代、释放 JDBC 资源并原样抛出回调异常（包括 `SQLException`）。
自定义 `SqlExecutor` 必须自行实现
`forEach`，接口不会回退到 `selectList`。

使用 `TypeRef<Map<String, Long>>` 等带类型的投影时，JDBC 执行器按声明的值类型转换每一列。
目标为 `Number` 时保留驱动返回的数值类型（如 `Long`、`BigDecimal`），不统一转为浮点数。
原始 `Map` 保留驱动返回的值。SQL `NULL` 映射到基本类型时使用 Java 默认值，包装类型保留 `null`。
映射到 `char` 或 `Character` 时，非空值必须恰好包含一个 Java `char`，不会截取多字符文本的首字符。

`fetchSize` 只为 `forEach` 提供取数提示，不限制结果行数；不设置时沿用驱动默认值。
驱动是否分批取数取决于配置，例如 PostgreSQL 通常需要在关闭自动提交的事务中使用，
MySQL Connector/J 通常需要启用 `useCursorFetch=true`。`fetchSize` 不改变事务设置。

### 3. `DSLContext.query(resultType)` 投影查询

查询开始时确定结果类型，终端方法均不再携带类型参数：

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

支持：

- `orderBy(order -> order.desc(total))`
- `orderBy(order -> order.descAlias("total"))`
- `groupBy(ageGroup)`
- `groupByAlias("age_group")`
- `having(total.ge(2))`
- `having(h -> h.geAlias("total", 2))`

### 泛型返回类型

查询行包含泛型参数时使用 `TypeRef`；普通结果类仍直接传入 `Class`：

```java
List<Pair<String, Long>> totals = dsl.query(new TypeRef<Pair<String, Long>>() {})
        .select(key, Functions.count().as("value"))
        .from(member)
        .groupByAlias("key")
        .list();
```

ORM 会在行映射过程中保留捕获的 `Type`，因此 record 的 `K`、`V` 会解析为
`String`、`Long`，不会退化成 `Object`。

### join 快捷写法

```java
var users = UserTable.TABLE;
var manager = UserTable.TABLE.alias("manager");

var query = dsl.query(UserSummary.class)
        .select(users.name, manager.name)
        .from(users)
        .leftJoin(manager, on -> on.eq(users.id, manager.id));
```

现在列对列比较可以直接写：

```java
users.id.eq(manager.id)
users.age.ge(manager.age)
```

## `BaseMapper` 通用能力

当前示例已经覆盖：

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

可以把公共 SQL 能力实现成共享组件，再让业务 Mapper 通过接口继承得到这些方法。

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

支持的能力构造器：

- `(SqlExecutor)`
- `(SqlExecutor, Class<?>)`
- `(SqlExecutor, Table<?>)`

## SQL Dialect SPI

`kyra` 现在已经提供方言 SPI，用于承载：

- 标识符引用规则
- 分页渲染
- query/update/delete/insert renderer
- count rewrite

核心接口：

- `SqlDialect`
- `SqlDialectRegistry`
- `IdentifierPolicy`
- `PagingRenderer`
- `QueryRenderer`
- `UpdateRenderer`
- `DeleteRenderer`
- `InsertRenderer`
- `CountQueryRewriter`

当前默认方言注册器：

- MySQL
- MariaDB
- PostgreSQL
- SQLite
- Oracle
- SQL Server
- H2

## Spring Boot 集成

### 依赖

```kotlin
dependencies {
    implementation("org.byteora:kyra-spring-boot:$latest")
    annotationProcessor("org.byteora:kyra-orm-processor:$latest")
}
```

### 自动配置提供

存在 `DataSource` 时，`kyra-spring-boot` 会自动提供：

- `SqlExecutor`
- `DSLContext`
- `SqlPagingSupport`
- `SqlGenerator`
- Mapper Bean 注册器
- 如果 Spring Web 在 classpath 中，自动注册 `JsonMapper` 与基于 `kyra-json` 的 HTTP JSON `HttpMessageConverter`

### 注入查询入口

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

实体查询优先使用更简洁的表入口：

```java
User user = dsl.from(UserTable.TABLE)
        .where(UserTable.TABLE.id.eq(1L))
        .one();
```

CRUD 使用同一个实例：

```java
dsl.insert(user);
dsl.updateById(user);
dsl.deleteById(User.class, 1L);
```

## Excel

`kyra-excel` 是一个零依赖的 `.xlsx` 读写引擎，仅依赖 JDK，提供可链式调用的 API 和低内存流式写入。

### 依赖

```kotlin
dependencies {
    implementation("org.byteora:kyra-excel:$latest")
}
```

### 写入工作簿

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

### 大数据流式写入

大数据报表使用 `KyraExcel.stream(...)`。行数据按 256 KB 有界批次写入 xlsx ZIP，底层再使用 64 KB 输出缓冲，工作表数据不会随总行数累计在内存中：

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

以上示例结合 `kyra-orm` 使用，`kyra-excel` 本身不依赖 ORM。长编号建议写成文本，避免
Excel 打开时按数值精度舍入。单张表最多 1,048,576 行（含表头）。关闭工作簿会完成 ZIP 并关闭输出流。

可运行 `bash gradlew :kyra-excel:streamingReportStress` 在 64 MiB 堆上验证本地 XML 读取（72 MiB 空白填充、单个单元格），并生成和校验 1,024 列长文本宽行及 100 万行模拟数据。该任务不访问数据库，也不随常规测试运行。

流式行在添加单元格时记录样式，之后复用 `Cell` 并修改样式不会影响已添加的单元格。宽行的 XML 按单元格分批送入编码缓冲区，无需拼接整行 XML。

流式工作表只能向前写入：工作表必须依次创建，列宽需在第一行之前配置；开始下一行后，上一行不可再修改。样式、列宽、行高、跳列、公式和合并区域均受支持。内存主要取决于当前行、有界写入批次、样式和合并区域数量，而不是总行数。批次按字节而非行数或时间触发，避免行大小差异和频繁 `flush()`。`KyraExcel.stream(outputStream)` 可直接写入 HTTP 响应流。

### 读取工作簿

```java
ExcelWorkbook workbook = KyraExcel.open(Path.of("report.xlsx"));
ExcelSheet sheet = workbook.sheet("Report");

Object name = sheet.cell("A1").value();
String numberFormat = sheet.cell("B2").style().numberFormat();
String formula = sheet.cell("E2").formula().orElse(null);
```

本地文件建议用 `KyraExcel.open(path)`，直接从所需 ZIP 条目的解压流解析 XML，不额外缓存整张工作表的字节，也不加载内嵌图片。
`KyraExcel.read(inputStream)` 可读取任意输入流，此时会先缓存解压后的条目。两种方式仍在内存中构建 XML 树和工作簿，不是逐行流式读取。
逐行读取使用 `KyraExcel.readRows(path)` 或 `readRows(inputStream)`：回调可提前返回，文件按 ZIP 条目直接解析，
输入流会暂存 XML，解析关系后只保留工作表临时文件，不保留图片。共享字符串表驻留内存。
请用 try-with-resources 关闭读取器以释放文件。

导入时按 XML 命名空间识别工作表关系，并根据关系定位共享字符串和样式。
缺失工作表数据、无效共享字符串索引或非法布尔值会报错。保存时沿用原工作簿的
1900 或 1904 日期系统，新增 `Cell.date` 和 `Cell.datetime` 也按该系统编码。合并区域内
无样式、无内容的占位格不会创建 `ExcelCell` 对象。取消合并后，仅由该合并区域占用的行不再影响
`row()` 的追加位置。导入时省略行号可按单元格坐标推断，重复或冲突的坐标会报错。

另存时保留工作表的 `hidden`、`veryHidden` 状态以及显式隐藏的行和列。整段列宽按区间保存，
不会为每一列创建单独记录。只选中原活动工作表；
若它已隐藏或索引越界，则选中第一张可见工作表。工作簿没有可见工作表或工作表状态无效时，导入会报错。

默认读取仍返回 `Long` / `Double`，超出 `Long` 范围的整数返回字符串。导入金额或长整数时，
可用 `KyraExcel.open(path, NumberReadMode.EXACT)` 或 `KyraExcel.read(inputStream, NumberReadMode.EXACT)`。
精确模式将整数读为 `BigInteger`，将小数和科学记数法读为 `BigDecimal`，也适用于公式的数值缓存。
即使默认模式将大整数显示为字符串，未改写的数值单元格在保存和计算 `SUM` 时仍保留原始数值。
精度以 XLSX 文件实际保存的内容为准，无法恢复其他软件已舍入的数字。

普通工作簿按去除首尾空格、不区分大小写的名称查找工作表，重复调用 `sheet()` 返回同一张表。
流式工作簿只能新建工作表，因此拒绝重名。两种写入方式都会保留文本中的控制字符和换行，
并拒绝 `NaN` 和正负无穷作为数值或公式缓存。创建 `Cell` 或直接赋值时，会将 `AtomicLong` 等可变数值按其十进制文本保存为快照。

导入时按相对位置将 A1 格式的共享公式展开为独立公式，保留绝对引用。未编辑数据时，
重新保存会保留数值、字符串、布尔值和错误值等公式缓存。
ISO 日期单元格（`t="d"`）读为字符串，未改写时保留日期类型。涉及这类日期或错误值的 `SUM` 在缓存失效后交给 Excel 重算。
普通工作簿保存时可计算同一工作表内的 `SUM(A1:B2)` 及其嵌套依赖。同一列中逐行扩展的累计求和（如 `SUM($A$1:A2)`、`SUM($A$1:A3)`）复用本次保存已算出的部分，只累加新增行。
编辑数据、新建工作表、合并或取消合并单元格后，
从文件读入的公式缓存会失效，包括其他工作表中的跨表引用；不支持的公式和循环引用交给 Excel 打开时重算。
显式传入的 `Cell.formula(formula, cachedValue)` 优先。流式写入不回读历史行，需要缓存时请显式传入。

### 单元格工厂

`Cell` 提供按类型的工厂方法，会同时设置值与合适的数字格式：

| 工厂方法 | 用途 |
| --- | --- |
| `Cell.text(String)` | 文本值 |
| `Cell.number(Number)` | 原始数值 |
| `Cell.decimal(value, scale)` | 固定小数位 |
| `Cell.percent(value[, scale])` | 百分比 |
| `Cell.currency(value[, symbol[, scale]])` | 货币（默认 `¥`、2 位小数） |
| `Cell.date(...)` | 日期（`LocalDate` / `OffsetDateTime` / `String`） |
| `Cell.time(...)` | 时间（`LocalTime` / `OffsetDateTime` / `String`） |
| `Cell.datetime(...)` | 日期时间（`LocalDateTime` / `epochMillis` / `String`） |
| `Cell.formula(formula[, cachedValue])` | 公式单元格 |
| `Cell.blank()` | 空占位单元格 |

### 样式

通过 `Style` 辅助方法组合样式，再用 `Cell.style(...)` 或 `ExcelCell.style(...)` 应用：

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

可用的 `Style` 快捷方法包括 `bold()`、`italic()`、`fontColor(...)`、`fillColor(...)`、`numberFormat(...)`、`align(...)`、`center()`、`middle()`、`wrapText()`。

### 行、列与合并

- `sheet.row()` 总是在最后一个已用行之后追加，重新打开工作簿后也一样。读取或修改已有行请使用 `sheet.row(0)`（首行）或 `sheet.row("A3")`（第三行）。
- `row.cell(Cell...)` 从左到右写入单元格；`row.skip([count])` 留出空位。
- `sheet.width(col, w)` / `sheet.height(rowIndex, h)` 设置列宽与行高。
- `sheet.merge("A1:B1")` / `sheet.unmerge(...)` 管理合并区域。重复合并同一区域不会生效；不同区域不能共享单元格，导入时也会检查。
- 合并区域仅保留左上角单元格的值。流式写入时请在写出合并区域的首行前声明合并，已经写出的行不能回改。

## Quarkus 集成

### 依赖

```kotlin
dependencies {
    implementation("org.byteora:kyra-quarkus:$latest")
    annotationProcessor("org.byteora:kyra-orm-processor:$latest")
}
```

### 自动配置提供

存在 `DataSource` 时，`kyra-quarkus` 会自动提供：

- `SqlExecutor`
- `DSLContext`
- `SqlPagingSupport`
- `SqlGenerator`
- `JsonMapper`
- Quarkus REST 的 `application/json`、`application/*+json` 请求/响应体处理
- Mapper Bean 自动注册
- `@KyraScan` 生成表/Reflector，并通过 registry 按需安装

REST DTO 必须有生成的 Reflector。独立 DTO 添加 `@Reflect`；位于
`@KyraScan(tables = {...})` 包中的实体已经自动覆盖。Provider 会保留端点的泛型类型，
并直接使用 `JsonMapper` 的字节 API，不产生中间 `String`。

默认 Mapper 是 Quarkus `@DefaultBean`，应用可以通过 CDI Producer 覆盖：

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

### 用法

和 Spring Boot 一样，Quarkus 下仍然通过 `@KyraScan` 描述实体与 Mapper 包：

```java
@KyraScan(
        tables = {"com.example.quarkus.entity"},
        mapper = {"com.example.quarkus.mapper"}
)
public class KyraQuarkusConfig {
}
```

生成的 Mapper 可以直接通过 CDI 注入：

```java
@Inject
UserMapper userMapper;
```

`DSLContext` 可以通过 CDI 注入：

```java
@Inject
DSLContext dsl;

User user = dsl.from(Tables.get(User.class))
        .limit(1)
        .one();
```

## 本地构建与测试

运行全部测试：

```bash
./gradlew test
```

## 性能测试

`simple` 模块内置了基于 `JMH` 的性能测试，当前覆盖这些场景：

- 单条查询 `selectById`
- 范围查询 `selectByAgeRange`
- 相同的 H2 查询读取 1,000 行：`list()` 与 `forEach()` 的分配量对比
- 单条写入 `insertOne`
- 单条更新 `updateById`
- 单条删除 `deleteById`
- 分页查询 `page`
- 批量写入 `batchInsert(100 rows/batch)`

性能测试代码：

- `simple/src/test/java/com/example/simple/benchmark/SimpleMapperPerformanceBenchmark.java`

运行方式：

```bash
./gradlew :simple:jmh
```

只比较 ORM 逐行读取和 JSON 输出路径（查看 `gc.alloc.rate.norm`，单位为每次操作分配的字节数）：

```bash
bash gradlew :simple:jmh --args='SimpleMapperPerformanceBenchmark.kyraReadAll.* -prof gc'
bash gradlew :kyra-json:jmh '-PjmhArgs=JsonArrayCollectionBenchmark.kyraIntList.* -prof gc'
```

只看 `Kyra` / `MyBatis-Plus` / `jOOQ` / `Jimmer` 对比：

```bash
./gradlew :simple:jmh --args "SimpleMapperPerformanceBenchmark.(kyra|myBatisPlus|jooq|jimmer).* -wi 1 -i 3 -w 1s -r 1s -f 1"
```

说明：

- 默认基准模式为 `Throughput`
- 输出单位为 `ops/s`
- 数据库使用内存 `H2`
- 当前主对比维度是 `Kyra`、`MyBatis-Plus`、`jOOQ`、`Jimmer`
- `MyBatis` 查询基线代码仍保留在基准类中，便于后续单独补跑
- `updateById` 与 `deleteById` 场景会在基准过程中保证命中存在数据，避免退化为大量空操作

### 本地测试数据

测试环境：

- JDK `21`
- GraalVM CE `21.0.2`
- `1` 线程
- `1` 次预热 / `3` 次测量 / 每次 `1s`

#### 四框架结果


| 场景                 | Kyra (ops/s) | MyBatis-Plus (ops/s) | jOOQ (ops/s) | Jimmer (ops/s) |
| ------------------ | ------------ | -------------------- | ------------ | -------------- |
| `selectById`       | 134,580.343  | 64,546.749           | 86,021.502   | 89,088.124     |
| `selectByAgeRange` | 14,783.318   | 1,015.885            | 9,038.434    | 14,553.187     |
| `insertOne`        | 148,416.712  | 48,575.187           | 86,434.914   | 66,320.762     |
| `updateById`       | 146,268.050  | 33,746.205           | 83,948.316   | 55,267.412     |
| `deleteById`       | 115,751.885  | 30,104.550           | 69,977.608   | 115,694.329    |
| `page`             | 5,852.455    | 4,127.696            | 5,093.807    | 5,804.739      |
| `batchInsert`      | 3,981.074    | 1,411.412            | 1,921.091    | 1,754.450      |


批量写入按 `100 rows/batch` 折算吞吐：

- `Kyra`: `398,107 rows/s`
- `MyBatis-Plus`: `141,141 rows/s`
- `jOOQ`: `192,109 rows/s`
- `Jimmer`: `175,445 rows/s`

当前这组本地结果下，`Kyra` 在 `selectById`、`selectByAgeRange`、`insertOne`、`updateById`、`deleteById`、`page`、`batchInsert` 上最高。

#### 图表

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



图例：

- 第一组柱状为 `Kyra`
- 第二组柱状为 `MyBatis-Plus`
- 第三组柱状为 `jOOQ`
- 第四组柱状为 `Jimmer`

## License

基于 [Apache License, Version 2.0](https://www.apache.org/licenses/LICENSE-2.0) 开源。


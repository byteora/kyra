package org.byteora.kyra.spring.boot.autoconfigure;

import org.byteora.kyra.core.annotation.Reflect;
import org.byteora.kyra.core.runtime.GeneratedReflectors;
import org.byteora.kyra.core.runtime.*;
import org.byteora.kyra.orm.runtime.*;
import org.byteora.kyra.orm.query.DSLContext;
import org.byteora.kyra.orm.query.Page;
import org.byteora.kyra.orm.query.Paging;
import org.byteora.kyra.orm.query.Tables;
import org.byteora.kyra.spring.boot.autoconfigure.collision.CollisionMapperKyraConfig;
import org.byteora.kyra.spring.boot.autoconfigure.mapper.TestUser;
import org.byteora.kyra.spring.boot.autoconfigure.mapper.TestMapperKyraConfig;
import org.byteora.kyra.spring.boot.autoconfigure.mapper.TestUserMapper;
import org.byteora.kyra.spring.boot.SpringTransactionSqlExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.aot.generate.ClassNameGenerator;
import org.springframework.aot.generate.DefaultGenerationContext;
import org.springframework.aot.generate.InMemoryGeneratedFiles;
import org.springframework.beans.factory.config.RuntimeBeanReference;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.aot.ApplicationContextAotGenerator;
import org.springframework.javapoet.ClassName;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class KyraAutoConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(KyraAutoConfiguration.class));

    private static void registerTxRowReflector() {
        ReflectorRegistry.clear();
        ReflectorRegistry.register(TxRow.class, GeneratedReflectors.load(TxRow.class));
    }

    @Test
    void shouldAutoConfigureSqlExecutorFromDataSource() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class)
                .run(context -> {
                    SqlExecutor first = context.getBean(SqlExecutor.class);
                    SqlExecutor second = context.getBean(SqlExecutor.class);
                    assertInstanceOf(SpringTransactionSqlExecutor.class, first);
                    assertSame(first, second);
                    assertInstanceOf(DefaultSqlPagingSupport.class, context.getBean(SqlPagingSupport.class));
                    assertSame(context.getBean(DSLContext.class), context.getBean(DSLContext.class));
                });
    }

    @Test
    void shouldBackOffForCustomDslContext() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class, CustomDslContextConfig.class)
                .run(context -> assertSame(
                        context.getBean("customDslContext"),
                        context.getBean(DSLContext.class)
                ));
    }

    @Test
    void shouldUseCustomPagingSupportAndInterceptors() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class, CustomBeansConfig.class)
                .run(context -> {
                    SpringTransactionSqlExecutor sqlSession = context.getBean(SpringTransactionSqlExecutor.class);
                    SqlPagingSupport pagingSupport = context.getBean(SqlPagingSupport.class);
                    assertSame(pagingSupport, sqlSession.getSqlPagingSupport());
                    assertSame(context.getBean("testInterceptor"), sqlSession.getInterceptors().getFirst());
                });
    }

    @Test
    void shouldParticipateInSpringTransactionRollback() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class, TransactionConfig.class)
                .run(context -> {
                    registerTxRowReflector();

                    DataSource dataSource = context.getBean(DataSource.class);
                    try (var connection = dataSource.getConnection();
                         var statement = connection.createStatement()) {
                        statement.execute("drop table if exists tx_demo");
                        statement.execute("create table tx_demo(id bigint primary key, name varchar(32))");
                    }

                    TransactionTemplate template = context.getBean(TransactionTemplate.class);
                    SqlExecutor sqlExecutor = context.getBean(SqlExecutor.class);
                    DSLContext dsl = context.getBean(DSLContext.class);

                    var managed = assertInstanceOf(SpringTransactionSqlExecutor.class, sqlExecutor);
                    template.executeWithoutResult(status -> {
                        assertThrows(UnsupportedOperationException.class, () -> managed.inTransaction(() -> 1));
                        assertEquals(2, sqlExecutor.executeOrderedBatch(List.of(
                                new SqlRequest("insert into tx_demo(id, name) values(?, ?)", new Object[]{1L, "demo"}),
                                new SqlRequest("update tx_demo set name=? where id=?", new Object[]{"changed", 1L}))));
                        assertEquals("changed", sqlExecutor.selectOne("select name from tx_demo", null, String.class));
                        status.setRollbackOnly();
                    });

                    TxRow row = dsl.from(TxRowTable.TX_DEMO)
                            .where(TxRowTable.TX_DEMO.id.eq(1L))
                            .one();
                    assertNull(row);
                });
    }

    @Test
    void shouldSupportInjectedDslContextQueryLayers() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class)
                .run(context -> {
                    registerTxRowReflector();

                    DataSource dataSource = context.getBean(DataSource.class);
                    try (var connection = dataSource.getConnection();
                         var statement = connection.createStatement()) {
                        statement.execute("drop table if exists tx_demo");
                        statement.execute("create table tx_demo(id bigint primary key, name varchar(32))");
                        statement.execute("insert into tx_demo(id, name) values (1, 'a'), (2, 'b')");
                    }

                    DSLContext dsl = context.getBean(DSLContext.class);
                    TxRow one = dsl.query(TxRow.class)
                            .selectAll()
                            .from(TxRowTable.TX_DEMO)
                            .orderBy(order -> order.asc(TxRowTable.TX_DEMO.id))
                            .limit(1)
                            .one();
                    assertEquals(1L, one.getId());

                    one = dsl.from(TxRowTable.TX_DEMO)
                            .where(TxRowTable.TX_DEMO.id.eq(1L))
                            .one();
                    assertEquals(1, one.getId());

                    assertEquals(2, dsl.from(TxRowTable.TX_DEMO).list().size());
                    assertEquals(2L, dsl.from(TxRowTable.TX_DEMO).count());
                    assertTrue(dsl.from(TxRowTable.TX_DEMO)
                            .where(TxRowTable.TX_DEMO.name.eq("b"))
                            .exists());

                    Paging paging = new Paging();
                    paging.setCurrent(1);
                    paging.setSize(1);
                    Page<TxRow> page = dsl.from(TxRowTable.TX_DEMO)
                            .orderBy(order -> order.asc(TxRowTable.TX_DEMO.id))
                            .page(paging);
                    assertEquals(1, page.current());
                    assertEquals(2L, page.total());
                    assertEquals(1, page.records().size());
                });
    }

    @Test
    void shouldSupportInjectedDslContextFromShortcut() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class)
                .run(context -> {
                    registerTxRowReflector();

                    DataSource dataSource = context.getBean(DataSource.class);
                    try (var connection = dataSource.getConnection();
                         var statement = connection.createStatement()) {
                        statement.execute("drop table if exists tx_demo");
                        statement.execute("create table tx_demo(id bigint primary key, name varchar(32))");
                        statement.execute("insert into tx_demo(id, name) values (1, 'a'), (2, 'b')");
                    }

                    DSLContext dsl = context.getBean(DSLContext.class);
                    TxRow one = dsl.from(TxRowTable.TX_DEMO)
                            .orderBy(order -> order.asc(TxRowTable.TX_DEMO.id))
                            .limit(1)
                            .one();

                    assertEquals(1L, one.getId());
                });
    }

    @Test
    void shouldSupportInjectedDslContextQueryDsl() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class)
                .run(context -> {
                    registerTxRowReflector();
                    Tables.register(TxRow.class, TxRowTable.TX_DEMO);

                    DataSource dataSource = context.getBean(DataSource.class);
                    try (var connection = dataSource.getConnection();
                         var statement = connection.createStatement()) {
                        statement.execute("drop table if exists tx_demo");
                        statement.execute("create table tx_demo(id bigint primary key, name varchar(32))");
                        statement.execute("insert into tx_demo(id, name) values (1, 'a'), (2, 'b')");
                    }

                    DSLContext dsl = context.getBean(DSLContext.class);
                    TxRow one = dsl.query(TxRow.class)
                            .selectAll()
                            .from(TxRowTable.TX_DEMO)
                            .orderBy(order -> order.asc(TxRowTable.TX_DEMO.id))
                            .limit(1)
                            .one();

                    assertEquals(1L, one.getId());
                });
    }

    @Test
    void shouldSupportInjectedDslContextCrudHelpers() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class)
                .run(context -> {
                    registerTxRowReflector();
                    Tables.register(TxRow.class, TxRowTable.TX_DEMO);

                    DataSource dataSource = context.getBean(DataSource.class);
                    try (var connection = dataSource.getConnection();
                         var statement = connection.createStatement()) {
                        statement.execute("drop table if exists tx_demo");
                        statement.execute("create table tx_demo(id bigint auto_increment primary key, name varchar(32))");
                    }

                    DSLContext dsl = context.getBean(DSLContext.class);
                    TxRow inserted = new TxRow();
                    inserted.setName("demo");
                    assertEquals(1, dsl.insert(inserted));

                    TxRow update = new TxRow();
                    update.setId(1L);
                    update.setName("demo-updated");
                    assertEquals(1, dsl.updateById(update));

                    assertEquals(1, dsl.deleteById(TxRow.class, 1L));
                });
    }

    @Test
    void mapperFactoriesAreNotEntitiesWhenScannedPackagesOverlap() throws Exception {
        var factory = org.byteora.kyra.orm.mapper.MapperRegistry.load().factory(TestUserMapper.class);
        try (var stream = TestUserMapper.class.getResourceAsStream("/gen/kyra-generated.idx")) {
            org.junit.jupiter.api.Assertions.assertNotNull(stream);
            var index = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(index.contains("TABLE|" + TestUser.class.getName() + "|"));
            org.junit.jupiter.api.Assertions.assertFalse(index.contains("|" + factory.getClass().getName() + "|"));
        }
    }

    @Test
    void shouldRegisterMapperBeansIntoSpringContainer() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class, TestMapperKyraConfig.class)
                .run(context -> {
                    var definition = assertInstanceOf(org.springframework.beans.factory.support.RootBeanDefinition.class,
                            context.getBeanFactory().getMergedBeanDefinition(TestUserMapper.class.getName()));
                    assertNull(definition.getInstanceSupplier());
                    var argument = definition.getConstructorArgumentValues().getIndexedArgumentValue(0, null);
                    assertEquals("sqlExecutor", assertInstanceOf(RuntimeBeanReference.class, argument.getValue()).getBeanName());
                    DataSource dataSource = context.getBean(DataSource.class);
                    try (var connection = dataSource.getConnection();
                         var statement = connection.createStatement()) {
                        statement.execute("drop table if exists test_user");
                        statement.execute("create table test_user(id bigint auto_increment primary key, name varchar(32))");
                        statement.execute("insert into test_user(name) values ('spring-user')");
                    }

                    TestUserMapper mapper = context.getBean(TestUserMapper.class);
                    TestUser user = mapper.selectById(1L);

                    assertEquals("spring-user", user.getName());
                });
    }

    @Test
    void indexedMapperDefinitionsAreAheadOfTimeCompatible() {
        var context = new AnnotationConfigApplicationContext();
        context.register(KyraAutoConfiguration.class, DataSourceConfig.class, TestMapperKyraConfig.class);
        var generation = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get(KyraAutoConfiguration.class)), new InMemoryGeneratedFiles());
        try {
            new ApplicationContextAotGenerator().processAheadOfTime(context, generation);
        } finally {
            context.close();
        }
    }

    @Test
    void shouldRegisterMappersWithSameSimpleNameUsingQualifiedBeanNames() {
        contextRunner
                .withUserConfiguration(DataSourceConfig.class, CollisionMapperKyraConfig.class)
                .run(context -> {
                    DataSource dataSource = context.getBean(DataSource.class);
                    try (var connection = dataSource.getConnection();
                         var statement = connection.createStatement()) {
                        statement.execute("drop table if exists left_user");
                        statement.execute("drop table if exists right_user");
                        statement.execute("create table left_user(id bigint primary key, name varchar(32))");
                        statement.execute("create table right_user(id bigint primary key, name varchar(32))");
                        statement.execute("insert into left_user(id, name) values (1, 'left-user')");
                        statement.execute("insert into right_user(id, name) values (1, 'right-user')");
                    }

                    var leftMapper = context.getBean(org.byteora.kyra.spring.boot.autoconfigure.collision.left.UserMapper.class);
                    var rightMapper = context.getBean(org.byteora.kyra.spring.boot.autoconfigure.collision.right.UserMapper.class);
                    var leftBean = context.getBean("org.byteora.kyra.spring.boot.autoconfigure.collision.left.UserMapper");
                    var rightBean = context.getBean("org.byteora.kyra.spring.boot.autoconfigure.collision.right.UserMapper");

                    assertTrue(leftBean instanceof org.byteora.kyra.spring.boot.autoconfigure.collision.left.UserMapper);
                    assertTrue(rightBean instanceof org.byteora.kyra.spring.boot.autoconfigure.collision.right.UserMapper);
                    assertEquals("left-user", leftMapper.selectById(1L).getName());
                    assertEquals("right-user", rightMapper.selectById(1L).getName());
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class DataSourceConfig {
        @Bean
        DataSource dataSource() {
            DriverManagerDataSource dataSource = new DriverManagerDataSource();
            dataSource.setDriverClassName("org.h2.Driver");
            dataSource.setUrl("jdbc:h2:mem:kyra-spring;MODE=MySQL;DB_CLOSE_DELAY=-1");
            dataSource.setUsername("sa");
            dataSource.setPassword("");
            return dataSource;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomBeansConfig {
        @Bean
        SqlPagingSupport customPagingSupport() {
            return new DefaultSqlPagingSupport();
        }

        @Bean
        SqlInterceptor testInterceptor() {
            return (context, request) -> request;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomDslContextConfig {
        @Bean
        DSLContext customDslContext(SqlExecutor sqlExecutor) {
            return new DSLContext(sqlExecutor);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TransactionConfig {
        @Bean
        DataSourceTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        TransactionTemplate transactionTemplate(DataSourceTransactionManager transactionManager) {
            return new TransactionTemplate(transactionManager);
        }
    }

    @Reflect
    public static final class TxRow {
        private Long id;
        private String name;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }
    }

    static final class TxRowTable extends org.byteora.kyra.orm.query.Table<TxRow> {
        static final TxRowTable TX_DEMO = new TxRowTable();

        final org.byteora.kyra.orm.query.Column<TxRow, Long> id = column("id", Long.class);
        final org.byteora.kyra.orm.query.Column<TxRow, String> name = column("name", String.class);

        private TxRowTable() {
            super(TxRow.class, "tx_demo");
        }

        @Override
        public org.byteora.kyra.orm.query.Column<TxRow, ?> idColumn() {
            return id;
        }

        @Override
        public String fieldName(String column) {
            return switch (column) {
                case "id" -> "id";
                case "name" -> "name";
                default -> column;
            };
        }

        @Override
        public String columnName(String field) {
            return switch (field) {
                case "id" -> "id";
                case "name" -> "name";
                default -> field;
            };
        }
    }

}

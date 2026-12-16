package org.byteora.kyra.orm.runtime;

import java.util.Objects;

/**
 * Immutable set of execution policies. Service references are shared, not cloned.
 * A null database type enables JDBC inference; a null id generator uses the default strategy.
 */
public record SqlConfiguration(DbType dbType, SqlGenerator sqlGenerator, SqlPagingSupport pagingSupport,
                               TypeConverter typeConverter, IdGenerator idGenerator,
                               boolean allowsUnqualifiedWrites, int writeBatchSize) {
    public SqlConfiguration {
        Objects.requireNonNull(sqlGenerator, "sqlGenerator");
        Objects.requireNonNull(pagingSupport, "pagingSupport");
        Objects.requireNonNull(typeConverter, "typeConverter");
        if (writeBatchSize < 1) throw new IllegalArgumentException("writeBatchSize must be positive");
    }

    public static SqlConfiguration defaults() {
        return new SqlConfiguration(null, new DefaultSqlGenerator(), new DefaultSqlPagingSupport(),
                new TypeConverter(), null, false, 512);
    }

    public SqlConfiguration withDbType(DbType value) {
        return new SqlConfiguration(value, sqlGenerator, pagingSupport, typeConverter, idGenerator,
                allowsUnqualifiedWrites, writeBatchSize);
    }

    public SqlConfiguration withSqlGenerator(SqlGenerator value) {
        return new SqlConfiguration(dbType, value, pagingSupport, typeConverter, idGenerator,
                allowsUnqualifiedWrites, writeBatchSize);
    }

    public SqlConfiguration withPagingSupport(SqlPagingSupport value) {
        return new SqlConfiguration(dbType, sqlGenerator, value, typeConverter, idGenerator,
                allowsUnqualifiedWrites, writeBatchSize);
    }

    public SqlConfiguration withTypeConverter(TypeConverter value) {
        return new SqlConfiguration(dbType, sqlGenerator, pagingSupport, value, idGenerator,
                allowsUnqualifiedWrites, writeBatchSize);
    }

    public SqlConfiguration withIdGenerator(IdGenerator value) {
        return new SqlConfiguration(dbType, sqlGenerator, pagingSupport, typeConverter, value,
                allowsUnqualifiedWrites, writeBatchSize);
    }

    public SqlConfiguration withAllowsUnqualifiedWrites(boolean value) {
        return new SqlConfiguration(dbType, sqlGenerator, pagingSupport, typeConverter, idGenerator,
                value, writeBatchSize);
    }

    public SqlConfiguration withWriteBatchSize(int value) {
        return new SqlConfiguration(dbType, sqlGenerator, pagingSupport, typeConverter, idGenerator,
                allowsUnqualifiedWrites, value);
    }
}

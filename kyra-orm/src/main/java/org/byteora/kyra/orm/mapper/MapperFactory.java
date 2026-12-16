package org.byteora.kyra.orm.mapper;

import org.byteora.kyra.orm.query.Table;
import org.byteora.kyra.orm.query.Tables;
import org.byteora.kyra.orm.runtime.SqlExecutor;

import java.util.Optional;

/** Generated service provider. Factories are stateless and never retain an executor. */
public interface MapperFactory {
    Class<?> mapperType();
    Class<?> implementationType();
    Object create(SqlExecutor executor);

    /** XML-only mappers need not have a primary entity. */
    default Class<?> entityType() {
        return null;
    }

    default Optional<Table<?>> table() {
        Class<?> entity = entityType();
        return entity == null || Tables.indexOf(entity) < 0 ? Optional.empty() : Optional.of(Tables.get(entity));
    }
}

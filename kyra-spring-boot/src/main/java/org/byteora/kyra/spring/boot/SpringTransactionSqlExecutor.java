package org.byteora.kyra.spring.boot;

import org.byteora.kyra.orm.runtime.SqlInterceptor;
import org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor;
import org.springframework.jdbc.datasource.DataSourceUtils;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.Collection;
import java.util.function.Supplier;

public class SpringTransactionSqlExecutor extends DefaultSqlExecutor {
    public SpringTransactionSqlExecutor(DataSource dataSource) {
        super(dataSource);
    }

    public void addInterceptor(Collection<SqlInterceptor> interceptors) {
        super.addInterceptor(interceptors);
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        throw new UnsupportedOperationException("Use Spring @Transactional or TransactionTemplate");
    }

    @Override
    protected Connection openConnection() {
        return new DelegateConnection(DataSourceUtils.getConnection(getDataSource()), getDataSource());
    }
}

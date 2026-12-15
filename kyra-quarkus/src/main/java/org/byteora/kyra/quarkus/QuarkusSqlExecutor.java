package org.byteora.kyra.quarkus;

import org.byteora.kyra.orm.runtime.SqlInterceptor;
import org.byteora.kyra.orm.runtime.jdbc.DefaultSqlExecutor;

import javax.sql.DataSource;
import java.util.Collection;
import java.util.function.Supplier;

public class QuarkusSqlExecutor extends DefaultSqlExecutor {
    public QuarkusSqlExecutor(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        throw new UnsupportedOperationException("Use Quarkus @Transactional or QuarkusTransaction");
    }

    public void addInterceptor(Collection<SqlInterceptor> interceptors) {
        super.addInterceptor(interceptors);
    }
}

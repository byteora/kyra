package org.byteora.kyra.orm.runtime.jdbc;

import org.byteora.kyra.orm.runtime.DbType;
import org.byteora.kyra.orm.runtime.SqlExecutorException;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;

/** JDBC metadata to the built-in dialect id. Unknown products stay on MySQL syntax. */
final class DbTypes {
    private DbTypes() {
    }

    static DbType infer(Connection connection) {
        try {
            String url = connection.getMetaData().getURL();
            if (url != null) {
                String normalized = url.toLowerCase(Locale.ROOT);
                if (normalized.startsWith("jdbc:h2:")) return DbType.H2;
                if (normalized.startsWith("jdbc:mysql:")) return DbType.MYSQL;
                if (normalized.startsWith("jdbc:postgresql:")) return DbType.POSTGRESQL;
                if (normalized.startsWith("jdbc:mariadb:")) return DbType.MARIADB;
                if (normalized.startsWith("jdbc:sqlite:")) return DbType.SQLITE;
                if (normalized.startsWith("jdbc:oracle:")) return DbType.ORACLE;
                if (normalized.startsWith("jdbc:sqlserver:")) return DbType.SQLSERVER;
            }
            String productName = connection.getMetaData().getDatabaseProductName();
            if (productName != null) {
                String normalized = productName.toLowerCase(Locale.ROOT);
                if (normalized.contains("h2")) return DbType.H2;
                if (normalized.contains("mysql")) return DbType.MYSQL;
                if (normalized.contains("postgresql")) return DbType.POSTGRESQL;
                if (normalized.contains("mariadb")) return DbType.MARIADB;
                if (normalized.contains("sqlite")) return DbType.SQLITE;
                if (normalized.contains("oracle")) return DbType.ORACLE;
                if (normalized.contains("sql server")) return DbType.SQLSERVER;
            }
            return DbType.MYSQL;
        } catch (SQLException ex) {
            throw new SqlExecutorException("Failed to infer DbType from DataSource", ex);
        }
    }
}

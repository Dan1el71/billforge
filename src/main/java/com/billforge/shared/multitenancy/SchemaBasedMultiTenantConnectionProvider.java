package com.billforge.shared.multitenancy;

import com.billforge.shared.constant.SchemaConstants;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.engine.jdbc.connections.spi.MultiTenantConnectionProvider;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

@Component
@Slf4j
public class SchemaBasedMultiTenantConnectionProvider implements MultiTenantConnectionProvider<String> {

    private final DataSource dataSource;

    public SchemaBasedMultiTenantConnectionProvider(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public Connection getAnyConnection() throws SQLException {
        Connection connection = dataSource.getConnection();
        try {
            setSearchPath(connection, SchemaConstants.PUBLIC_SCHEMA);
            return connection;
        } catch (SQLException | RuntimeException e) {
            closeQuietly(connection, e);
            throw e;
        }
    }

    @Override
    public void releaseAnyConnection(Connection connection) throws SQLException {
        connection.close();
    }

    @Override
    public Connection getConnection(String tenantIdentifier) throws SQLException {
        String schema = requireValidSchema(tenantIdentifier);
        log.debug(">>> getConnection called for schema: '{}'", schema);

        Connection connection = getAnyConnection();
        try {
            setSearchPath(connection, schema);
            return connection;
        } catch (SQLException | RuntimeException e) {
            closeQuietly(connection, e);
            throw e;
        }
    }

    @Override
    public void releaseConnection(String tenantIdentifier, Connection connection) throws SQLException {
        try {
            setSearchPath(connection, SchemaConstants.PUBLIC_SCHEMA);
        } finally {
            // Always return the connection to the pool, even if resetting the
            // search_path fails. Otherwise a failed connection leaks a slot.
            releaseAnyConnection(connection);
        }
    }

    @Override
    public boolean supportsAggressiveRelease() {
        return true;
    }

    @Override
    public boolean isUnwrappableAs(Class<?> unwrapType) {
        return false;
    }

    @Override
    public <T> T unwrap(Class<T> unwrapType) {
        throw new UnsupportedOperationException("Cannot unwrap to " + unwrapType);
    }

    private void setSearchPath(Connection connection, String schema) throws SQLException {
        String searchPath = SchemaConstants.PUBLIC_SCHEMA.equals(schema)
                ? "\"" + SchemaConstants.PUBLIC_SCHEMA + "\""
                : "\"" + schema + "\", " + SchemaConstants.PUBLIC_SCHEMA;

        // The Statement must be closed before the connection is returned to
        // the caller; try-with-resources guarantees it on every path.
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET search_path TO " + searchPath);
        }
    }

    private String requireValidSchema(String tenantIdentifier) throws SQLException {
        try {
            return SchemaNameValidator.requireValid(tenantIdentifier);
        } catch (IllegalArgumentException e) {
            throw new SQLException(e.getMessage(), e);
        }
    }

    private void closeQuietly(Connection connection, Exception failure) {
        try {
            connection.close();
        } catch (SQLException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }
}

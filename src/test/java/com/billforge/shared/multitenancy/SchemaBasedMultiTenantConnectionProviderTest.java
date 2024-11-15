package com.billforge.shared.multitenancy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Schema-based connection provider")
class SchemaBasedMultiTenantConnectionProviderTest {

    @Test
    @DisplayName("getConnection validates the schema and closes the SET statement")
    void getConnection_closesStatementAndSetsTenantSearchPath() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        List<Statement> statements = new ArrayList<>();
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenAnswer(invocation -> {
            Statement statement = mock(Statement.class);
            statements.add(statement);
            return statement;
        });

        SchemaBasedMultiTenantConnectionProvider provider =
                new SchemaBasedMultiTenantConnectionProvider(dataSource);

        Connection result = provider.getConnection("schema_acme_1795627312011");

        assertEquals(connection, result);
        assertEquals(2, statements.size(), "public reset + tenant search_path statements");
        verify(statements.get(0)).execute("SET search_path TO \"public\"");
        verify(statements.get(1)).execute(
                "SET search_path TO \"schema_acme_1795627312011\", public");
        statements.forEach(statement -> {
            try {
                verify(statement).close();
            } catch (SQLException e) {
                throw new AssertionError(e);
            }
        });
        verify(connection, never()).close();
    }

    @Test
    @DisplayName("an invalid schema is rejected before a connection is borrowed")
    void getConnection_rejectsUnsafeSchema() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        SchemaBasedMultiTenantConnectionProvider provider =
                new SchemaBasedMultiTenantConnectionProvider(dataSource);

        SQLException error = assertThrows(SQLException.class,
                () -> provider.getConnection("schema\"; DROP SCHEMA public; --"));

        assertTrue(error.getMessage().toLowerCase().contains("invalid schema name"));
        verify(dataSource, never()).getConnection();
    }

    @Test
    @DisplayName("a failed SET closes the borrowed connection instead of leaking it")
    void getConnection_closesConnectionWhenSetFails() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement first = mock(Statement.class);
        Statement second = mock(Statement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(first, second);
        org.mockito.Mockito.doThrow(new SQLException("search_path denied"))
                .when(second).execute(anyString());

        SchemaBasedMultiTenantConnectionProvider provider =
                new SchemaBasedMultiTenantConnectionProvider(dataSource);

        assertThrows(SQLException.class, () -> provider.getConnection("schema_acme_1"));

        verify(first).close();
        verify(second).close();
        verify(connection).close();
    }

    @Test
    @DisplayName("releaseConnection resets the search_path and always closes the connection")
    void releaseConnection_resetsAndCloses() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);

        SchemaBasedMultiTenantConnectionProvider provider =
                new SchemaBasedMultiTenantConnectionProvider(dataSource);

        provider.releaseConnection("schema_acme_1", connection);

        verify(statement).execute("SET search_path TO \"public\"");
        verify(statement).close();
        verify(connection).close();
    }

    @Test
    @DisplayName("releaseConnection still closes when the reset fails")
    void releaseConnection_closesWhenResetFails() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.execute(anyString())).thenThrow(new SQLException("reset failed"));

        SchemaBasedMultiTenantConnectionProvider provider =
                new SchemaBasedMultiTenantConnectionProvider(dataSource);

        assertThrows(SQLException.class,
                () -> provider.releaseConnection("schema_acme_1", connection));

        verify(statement).close();
        verify(connection).close();
    }

    @Test
    @DisplayName("getAnyConnection closes its own SET statement")
    void getAnyConnection_closesStatement() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);

        SchemaBasedMultiTenantConnectionProvider provider =
                new SchemaBasedMultiTenantConnectionProvider(dataSource);

        assertEquals(connection, provider.getAnyConnection());
        verify(statement).execute("SET search_path TO \"public\"");
        verify(statement).close();
        verify(connection, never()).close();
    }

    @Test
    @DisplayName("a name longer than PostgreSQL's identifier limit is invalid")
    void validator_rejectsLongNames() {
        assertFalse(SchemaNameValidator.isValid("a".repeat(64)));
        assertFalse(SchemaNameValidator.isValid("Schema_Upper"));
        assertFalse(SchemaNameValidator.isValid("schema-acme"));
        assertTrue(SchemaNameValidator.isValid("schema_acme_1795627312011"));
        assertEquals("public", SchemaNameValidator.requireValid("public"));
        assertThrows(IllegalArgumentException.class,
                () -> SchemaNameValidator.requireValid(null));
    }
}

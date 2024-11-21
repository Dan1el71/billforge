package com.billforge.support;

import com.billforge.tenant.service.TenantFlywayMigrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit coverage for the teardown retry policy. Only PostgreSQL SQLState
 * 40P01 (deadlock_detected) is retried; every other failure is surfaced
 * immediately with the schema name and SQLState.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("TestSchemaHelper drop retry policy")
class TestSchemaHelperTest {

    @Mock private TenantFlywayMigrationService flywayMigrationService;
    @Mock private DataSource dataSource;
    @Mock private Connection connection;
    @Mock private Statement statement;
    @Mock private AsyncTestHelper asyncTestHelper;

    private TestSchemaHelper helper;

    @BeforeEach
    void setUp() throws SQLException {
        helper = new TestSchemaHelper(flywayMigrationService, dataSource, asyncTestHelper);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
    }

    @Test
    @DisplayName("a transient deadlock is retried and then succeeds")
    void transientDeadlock_retried() throws SQLException {
        when(statement.execute(anyString()))
                .thenThrow(new SQLException("deadlock detected", "40P01"))
                .thenReturn(false);

        helper.dropSchema("test_schema_retry");

        verify(statement, times(2)).execute(anyString());
        verify(asyncTestHelper).awaitIdle();
    }

    @Test
    @DisplayName("a persistent deadlock fails after the bounded attempts with context")
    void persistentDeadlock_failsWithContext() throws SQLException {
        when(statement.execute(anyString()))
                .thenThrow(new SQLException("deadlock detected", "40P01"));

        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> helper.dropSchema("test_schema_stuck"));

        assertTrue(failure.getMessage().contains("test_schema_stuck"));
        assertTrue(failure.getMessage().contains("5 attempt"));
        assertTrue(failure.getMessage().contains("40P01"));
        verify(statement, times(5)).execute(anyString());
    }

    @Test
    @DisplayName("a non-deadlock SQL error is not retried")
    void nonDeadlock_failsImmediately() throws SQLException {
        when(statement.execute(anyString()))
                .thenThrow(new SQLException("permission denied", "42501"));

        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> helper.dropSchema("test_schema_denied"));

        assertTrue(failure.getCause() instanceof SQLException);
        assertEquals("42501", ((SQLException) failure.getCause()).getSQLState());
        assertTrue(failure.getMessage().contains("42501"));
        verify(statement, times(1)).execute(anyString());
    }
}

package com.billforge.support;

import com.billforge.tenant.service.TenantFlywayMigrationService;
import com.billforge.shared.multitenancy.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class TestSchemaHelper {

    private static final String TEST_SCHEMA_PREFIX = "test_schema_";
    private static final int MAX_DROP_ATTEMPTS = 5;
    private static final String DEADLOCK_SQL_STATE = "40P01";
    private static final long DROP_BACKOFF_BASE_MILLIS = 100;

    private final TenantFlywayMigrationService flywayMigrationService;
    private final DataSource dataSource;
    private final AsyncTestHelper asyncTestHelper;

    public String createFreshSchema() {
        String schemaName = TEST_SCHEMA_PREFIX + UUID.randomUUID().toString().substring(0, 8);
        log.info("Creating fresh test schema: {}", schemaName);

        flywayMigrationService.createSchemaAndMigrate(schemaName);

        TenantContext.setTenantId(1L);
        TenantContext.setCurrentSchema(schemaName);

        log.info("Test schema created and TenantContext initialized: {}", schemaName);
        return schemaName;
    }

    public void dropSchema(String schemaName) {
        if (schemaName == null || schemaName.isEmpty()) {
            log.warn("Cannot drop empty schema name");
            return;
        }

        log.info("Dropping test schema: {}", schemaName);

        try {
            // Async listeners must not hold a tenant-schema connection while
            // the schema is being dropped. This is normally instantaneous.
            asyncTestHelper.awaitIdle();
            dropSchemaWithDeadlockRetry(schemaName);
        } catch (IllegalStateException e) {
            throw new RuntimeException(
                    "Cannot drop test schema " + schemaName + ": async work did not drain", e);
        } finally {
            TenantContext.clear();
        }
    }

    private void dropSchemaWithDeadlockRetry(String schemaName) {
        for (int attempt = 1; attempt <= MAX_DROP_ATTEMPTS; attempt++) {
            try (Connection conn = dataSource.getConnection();
                 Statement stmt = conn.createStatement()) {
                stmt.execute("DROP SCHEMA IF EXISTS \"" + schemaName + "\" CASCADE");
                log.info("Successfully dropped schema: {} (attempt {})", schemaName, attempt);
                return;
            } catch (SQLException e) {
                boolean deadlock = DEADLOCK_SQL_STATE.equals(e.getSQLState());
                if (!deadlock || attempt == MAX_DROP_ATTEMPTS) {
                    log.error("Failed to drop schema: {} (attempt {}/{}, sqlState={})",
                            schemaName, attempt, MAX_DROP_ATTEMPTS, e.getSQLState(), e);
                    throw new RuntimeException(String.format(
                            "Failed to drop test schema %s after %d attempt(s) [sqlState=%s]",
                            schemaName, attempt, e.getSQLState()), e);
                }

                long backoffMillis = DROP_BACKOFF_BASE_MILLIS * attempt;
                log.warn("Transient deadlock dropping schema {} (attempt {}/{}, sqlState={}); retrying in {} ms",
                        schemaName, attempt, MAX_DROP_ATTEMPTS, e.getSQLState(), backoffMillis);
                sleepBeforeRetry(schemaName, backoffMillis);
            }
        }
    }

    private void sleepBeforeRetry(String schemaName, long backoffMillis) {
        try {
            Thread.sleep(backoffMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(
                    "Interrupted while retrying DROP SCHEMA for " + schemaName, e);
        }
    }

    public void clearTenantContext() {
        TenantContext.clear();
    }

    public void truncateAllTables(String schemaName) {
        if (schemaName == null || schemaName.isBlank()) {
            return;
        }

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {

            stmt.execute("SET CONSTRAINTS ALL DEFERRED");

            var tables = stmt.executeQuery(
                "SELECT tablename FROM pg_tables WHERE schemaname = '" + schemaName + "'"
            );

            while (tables.next()) {
                String tableName = tables.getString("tablename");
                if (!tableName.equals("flyway_schema_history")) {
                    stmt.execute("DELETE FROM \"" + schemaName + "\".\"" + tableName + "\"");
                }
            }

            log.debug("Truncated all tables in schema: {}", schemaName);
        } catch (Exception e) {
            log.warn("Failed to truncate tables in schema {}: {}", schemaName, e.getMessage());
        }
    }
}

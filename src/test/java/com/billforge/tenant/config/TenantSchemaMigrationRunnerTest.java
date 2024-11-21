package com.billforge.tenant.config;

import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.repository.TenantRepository;
import com.billforge.tenant.service.TenantFlywayMigrationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Existing tenant schema startup migration")
class TenantSchemaMigrationRunnerTest {

    private final TenantRepository tenantRepository = mock(TenantRepository.class);
    private final TenantFlywayMigrationService migrationService =
            mock(TenantFlywayMigrationService.class);
    private final TenantSchemaMigrationRunner runner =
            new TenantSchemaMigrationRunner(tenantRepository, migrationService);

    @Test
    @DisplayName("every existing tenant schema is migrated")
    void migratesEveryExistingSchema() {
        when(tenantRepository.findAll()).thenReturn(List.of(
                Tenant.builder().name("A").schemaName("schema_a").build(),
                Tenant.builder().name("B").schemaName("schema_b").build()));

        runner.run(new DefaultApplicationArguments());

        verify(migrationService).createSchemaAndMigrate("schema_a");
        verify(migrationService).createSchemaAndMigrate("schema_b");
    }

    @Test
    @DisplayName("a failed migration fails startup instead of leaving a stale schema")
    void failedMigrationFailsStartup() {
        when(tenantRepository.findAll()).thenReturn(List.of(
                Tenant.builder().name("A").schemaName("schema_a").build()));
        doThrow(new IllegalStateException("boom"))
                .when(migrationService).createSchemaAndMigrate("schema_a");

        assertThrows(IllegalStateException.class,
                () -> runner.run(new DefaultApplicationArguments()));
    }
}

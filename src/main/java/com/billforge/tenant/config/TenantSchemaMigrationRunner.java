package com.billforge.tenant.config;

import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.repository.TenantRepository;
import com.billforge.tenant.service.TenantFlywayMigrationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Applies pending tenant migrations to existing schemas at startup.
 *
 * <p>New tenants are migrated during signup, but tenants created before a new
 * file such as V23 would otherwise never receive it. Flyway is idempotent and
 * takes a per-schema lock, so running this on every instance is safe in a
 * multi-instance deployment. The check is disabled in tests, where schemas are
 * created and dropped explicitly.</p>
 */
@Component
@ConditionalOnProperty(
        name = "app.tenancy.migrate-existing-on-startup",
        havingValue = "true",
        matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class TenantSchemaMigrationRunner implements ApplicationRunner {

    private final TenantRepository tenantRepository;
    private final TenantFlywayMigrationService migrationService;

    @Override
    public void run(ApplicationArguments args) {
        List<Tenant> tenants = tenantRepository.findAll();
        log.info("Applying tenant Flyway migrations to {} existing schema(s)", tenants.size());

        for (Tenant tenant : tenants) {
            try {
                migrationService.createSchemaAndMigrate(tenant.getSchemaName());
            } catch (Exception e) {
                // Running with a schema that missed V23 would make the outbox
                // processor fail at runtime; fail the deployment instead.
                throw new IllegalStateException(
                        "Could not migrate existing tenant schema " + tenant.getSchemaName(), e);
            }
        }
    }
}

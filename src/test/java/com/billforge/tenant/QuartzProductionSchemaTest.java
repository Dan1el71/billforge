package com.billforge.tenant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Static checks for the production Quartz JDBC store.
 *
 * The production profile disables Quartz schema initialization, so the QRTZ_*
 * tables must be created by a public Flyway migration. These assertions need
 * no Docker: they read the migration and the profile YAML from the classpath.
 */
@DisplayName("Production Quartz schema")
class QuartzProductionSchemaTest {

    private static final String PUBLIC_MIGRATION = "db/migration/public/V10__create_quartz_tables.sql";

    private static final Set<String> REQUIRED_TABLES = Set.of(
            "QRTZ_JOB_DETAILS",
            "QRTZ_TRIGGERS",
            "QRTZ_SIMPLE_TRIGGERS",
            "QRTZ_CRON_TRIGGERS",
            "QRTZ_SIMPROP_TRIGGERS",
            "QRTZ_BLOB_TRIGGERS",
            "QRTZ_CALENDARS",
            "QRTZ_PAUSED_TRIGGER_GRPS",
            "QRTZ_FIRED_TRIGGERS",
            "QRTZ_SCHEDULER_STATE",
            "QRTZ_LOCKS");

    @Test
    @DisplayName("public V10 creates every QRTZ_ table in the public schema")
    void publicMigrationCreatesQuartzTables() throws IOException {
        String sql = readClasspath(PUBLIC_MIGRATION);
        Matcher matcher = Pattern
                .compile("CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+public\\.(QRTZ_[A-Z_]+)",
                        Pattern.CASE_INSENSITIVE)
                .matcher(sql);

        Set<String> createdTables = new HashSet<>();
        while (matcher.find()) {
            createdTables.add(matcher.group(1).toUpperCase(Locale.ROOT));
        }

        assertEquals(REQUIRED_TABLES, createdTables,
                "public V10 must create all Quartz tables used by the JDBC JobStore");
        assertTrue(sql.toUpperCase(Locale.ROOT).contains("ON PUBLIC.QRTZ_TRIGGERS"),
                "the migration must not rely on an implicit search_path for Quartz tables");
    }

    @Test
    @DisplayName("production profile expects Flyway-managed QRTZ_ tables")
    void productionProfileUsesFlywayManagedJdbcStore() throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("prod", new ClassPathResource("application-prod.yaml"));
        assertTrue(!sources.isEmpty(), "application-prod.yaml must be loadable");

        PropertySource<?> profile = sources.get(0);
        assertEquals("jdbc", profile.getProperty("spring.quartz.job-store-type"));
        assertEquals("never", profile.getProperty("spring.quartz.jdbc.initialize-schema"));
        assertEquals("QRTZ_", profile.getProperty("spring.quartz.properties.org.quartz.jobStore.tablePrefix"));
    }

    private String readClasspath(String location) throws IOException {
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(location)) {
            assertNotNull(stream, "classpath resource is missing: " + location);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}

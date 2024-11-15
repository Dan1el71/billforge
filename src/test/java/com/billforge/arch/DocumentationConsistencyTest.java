package com.billforge.arch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the claims that an independent review found stale:
 *
 * <ul>
 *   <li>tenant schemas are named {@code schema_<slug>_<epoch-millis>}, not
 *       {@code s_<tenantId>};</li>
 *   <li>the migration inventory must match the files on disk;</li>
 *   <li>the suite has no {@code @Disabled} tests, so the documentation must not
 *       claim otherwise.</li>
 * </ul>
 *
 * The test is intentionally filesystem-only: it runs without Spring or Docker.
 */
@DisplayName("Documentation and source consistency")
class DocumentationConsistencyTest {

    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path TENANT_MIGRATIONS =
            ROOT.resolve("src/main/resources/db/migration/tenant");
    private static final Path PUBLIC_MIGRATIONS =
            ROOT.resolve("src/main/resources/db/migration/public");

    /** Old schema example that must never return to docs or source comments. */
    private static final Pattern LEGACY_SCHEMA = Pattern.compile("\\bs_[0-9{<]");

    private static final List<String> STALE_MIGRATION_CLAIMS = List.of(
            "19 migrations",
            "19 migraciones",
            "20 migrations",
            "20 migraciones",
            "20 tenant migrations",
            "20 SQL migrations",
            "full set of 19",
            "All 19 migrations",
            "V1-V21",
            "V1-V22",
            "V1-V20",
            "V1 to V20",
            "V1 to V22",
            "22 migrations",
            "22 migraciones",
            "tenant schemas (22",
            "V1-V8 public",
            "public schema (10 migrations)"
    );

    private static final List<String> STALE_TESTING_CLAIMS = List.of(
            "still disabled or incomplete",
            "disabled or incomplete",
            "Several test classes are disabled",
            "siguen deshabilitadas o incompletas",
            "Varias clases de test siguen",
            "tests desactivados",
            "tests deshabilitados"
    );

    /** Publishers/listeners removed when the outbox became the only durable path. */
    private static final List<String> REMOVED_EVENT_CLASSES = List.of(
            "BillingEventPublisher",
            "AuthEventPublisher",
            "SubscriptionEventPublisher",
            "BusinessEventPublisher",
            "NotificationEventListener",
            "AuthEvent (internal)",
            "BusinessEvent (tenant"
    );

    private static final List<String> STALE_REFRESH_TOKEN_CLAIMS = List.of(
            "Rotating refresh tokens in Redis",
            "refresh token >30 days",
            "refresh-token-expiry: 2592000",
            "30 days old",
            "path=/api/auth/refresh",
            "`/api/auth/refresh`"
    );

    @Test
    @DisplayName("docs, README and source comments use the real schema naming")
    void schemaNamingMatchesSignupService() throws IOException {
        List<String> violations = new ArrayList<>();

        try (Stream<Path> paths = Stream.concat(
                documentationFiles(),
                Files.walk(ROOT.resolve("src/main/java")))) {
            paths.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".md")
                            || path.toString().endsWith(".java"))
                    .forEach(path -> scanFor(path, LEGACY_SCHEMA, violations));
        }

        assertTrue(violations.isEmpty(),
                "Legacy 's_<tenantId>' schema examples found:\n  "
                        + String.join("\n  ", violations));
    }

    @Test
    @DisplayName("documented migration ranges match the files on disk")
    void migrationCountsMatchFiles() throws IOException {
        long tenantCount = countSql(TENANT_MIGRATIONS);
        long publicCount = countSql(PUBLIC_MIGRATIONS);

        assertEquals(23, tenantCount,
                "tenant migration count changed; update docs and this assertion together");
        assertEquals(11, publicCount,
                "public migration count changed; update docs and this assertion together");

        String schemaMigrations = read("docs/07-data-model/schema-migrations.md");
        assertTrue(Pattern.compile("V1`?\\s+to\\s+`?V" + tenantCount)
                        .matcher(schemaMigrations).find(),
                "docs/07-data-model/schema-migrations.md must state V1 to V" + tenantCount);
        assertTrue(Pattern.compile("V1`?\\s+to\\s+`?V" + publicCount)
                        .matcher(schemaMigrations).find(),
                "docs/07-data-model/schema-migrations.md must state V1 to V" + publicCount);

        assertTrue(read("docs/01-architecture/system-design.md")
                        .contains("tenant schemas (" + tenantCount + " migrations per)"),
                "system-design.md must state the real tenant migration count");
        assertTrue(read("docs/01-architecture/system-design.md")
                        .contains("public schema (" + publicCount + " migrations)"),
                "system-design.md must state the real public migration count");

        List<String> stale = new ArrayList<>();
        try (Stream<Path> paths = documentationFiles()) {
            paths.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".md"))
                    .forEach(path -> {
                        String text = readQuietly(path);
                        for (String claim : STALE_MIGRATION_CLAIMS) {
                            if (text.contains(claim)) {
                                stale.add(ROOT.relativize(path) + " contains '" + claim + "'");
                            }
                        }
                    });
        }
        assertTrue(stale.isEmpty(),
                "Stale migration counts found:\n  " + String.join("\n  ", stale));
    }

    @Test
    @DisplayName("TECH_STACK migration tree lists every migration file")
    void techStackMigrationTreeIsComplete() throws IOException {
        String techStack = read("docs/00-overview/TECH_STACK.md");
        List<String> missing = new ArrayList<>();

        try (Stream<Path> tenant = Files.list(TENANT_MIGRATIONS);
             Stream<Path> publicSchema = Files.list(PUBLIC_MIGRATIONS)) {
            Stream.concat(tenant, publicSchema)
                    .filter(path -> path.toString().endsWith(".sql"))
                    .map(path -> path.getFileName().toString())
                    .filter(name -> !techStack.contains(name))
                    .forEach(missing::add);
        }

        assertTrue(missing.isEmpty(),
                "TECH_STACK.md is missing migration files: " + missing);
        assertTrue(techStack.contains("V23__create_outbox_deliveries.sql"),
                "the outbox delivery ledger migration must be documented");
    }

    @Test
    @DisplayName("no test is disabled and docs do not claim otherwise")
    void noDisabledTestsAndNoStaleClaim() throws IOException {
        List<String> disabled = new ArrayList<>();
        List<Path> testFiles = new ArrayList<>();
        long testMethods = 0;
        long testClasses = 0;

        try (Stream<Path> paths = Files.walk(ROOT.resolve("src/test/java"))) {
            List<Path> files = paths.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .toList();
            for (Path path : files) {
                String text = Files.readString(path);
                boolean isSelf = path.getFileName().toString()
                        .equals("DocumentationConsistencyTest.java");
                if (!isSelf && text.matches("(?s).*@Disabled\\b.*")) {
                    disabled.add(ROOT.relativize(path).toString());
                }
                String fileName = path.getFileName().toString();
                if (fileName.endsWith("Test.java") || fileName.endsWith("Tests.java")) {
                    testClasses++;
                    testFiles.add(path);
                    Matcher matcher = Pattern.compile("(?m)^\\s*@Test\\s*$").matcher(text);
                    while (matcher.find()) {
                        testMethods++;
                    }
                }
            }
        }

        assertTrue(disabled.isEmpty(),
                "@Disabled tests are not allowed by the testing policy: " + disabled);
        assertTrue(testFiles.size() > 0);

        List<String> stale = new ArrayList<>();
        try (Stream<Path> paths = documentationFiles()) {
            paths.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".md"))
                    .forEach(path -> {
                        String text = readQuietly(path);
                        for (String claim : STALE_TESTING_CLAIMS) {
                            if (text.toLowerCase(Locale.ROOT)
                                    .contains(claim.toLowerCase(Locale.ROOT))) {
                                stale.add(ROOT.relativize(path) + " contains '" + claim + "'");
                            }
                        }
                    });
        }
        assertTrue(stale.isEmpty(),
                "Documentation still claims disabled/incomplete tests:\n  "
                        + String.join("\n  ", stale));

        String summary = read("docs/00-overview/PROJECT_SUMMARY.md");
        Matcher declared = Pattern.compile(
                "Test sources: (\\d+) classes and (\\d+) `@Test`-annotated methods, (\\d+) disabled")
                .matcher(summary);
        assertTrue(declared.find(),
                "PROJECT_SUMMARY.md must declare test sources, @Test methods and disabled count");
        assertEquals(testClasses, Long.parseLong(declared.group(1)),
                "PROJECT_SUMMARY.md test class count is stale");
        assertEquals(testMethods, Long.parseLong(declared.group(2)),
                "PROJECT_SUMMARY.md @Test count is stale");
        assertEquals(0L, Long.parseLong(declared.group(3)));
    }

    @Test
    @DisplayName("removed event publishers and listeners do not reappear")
    void deadEventInfrastructureIsGone() throws IOException {
        List<String> present = new ArrayList<>();
        List.of(
                "src/main/java/com/billforge/billing/event/BillingEventPublisher.java",
                "src/main/java/com/billforge/auth/event/AuthEventPublisher.java",
                "src/main/java/com/billforge/billing/event/SubscriptionEventPublisher.java",
                "src/main/java/com/billforge/business/report/event/BusinessEventPublisher.java",
                "src/main/java/com/billforge/notification/listener/NotificationEventListener.java",
                "src/main/java/com/billforge/shared/event/auth/AuthEvent.java",
                "src/main/java/com/billforge/shared/event/business/BusinessEvent.java"
        ).forEach(path -> {
            if (Files.exists(ROOT.resolve(path))) {
                present.add(path);
            }
        });
        assertTrue(present.isEmpty(),
                "Unused event infrastructure was re-added: " + present);

        List<String> stale = new ArrayList<>();
        try (Stream<Path> paths = documentationFiles()) {
            paths.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".md"))
                    .forEach(path -> {
                        String text = readQuietly(path);
                        for (String removed : REMOVED_EVENT_CLASSES) {
                            if (text.contains(removed)) {
                                stale.add(ROOT.relativize(path) + " still mentions '" + removed + "'");
                            }
                        }
                    });
        }
        assertTrue(stale.isEmpty(),
                "Documentation still describes removed event infrastructure:\n  "
                        + String.join("\n  ", stale));
    }

    @Test
    @DisplayName("refresh-token docs match the 7-day tenant-schema implementation")
    void refreshTokenDocsMatchImplementation() throws IOException {
        String summary = read("docs/00-overview/PROJECT_SUMMARY.md");
        String authApi = read("docs/06-api/auth-api.md");

        assertTrue(summary.contains("`refresh_tokens`"),
                "PROJECT_SUMMARY must place refresh tokens in the tenant schema");
        assertFalse(summary.contains("Rotating refresh tokens in Redis"),
                "PROJECT_SUMMARY must not claim refresh tokens live in Redis");

        assertTrue(authApi.contains("604800000"),
                "auth-api must document the real 7-day refresh TTL (604800000 ms)");
        assertTrue(authApi.contains("/api/v1/auth/refresh"),
                "auth-api must document the real refresh cookie path");

        List<String> stale = new ArrayList<>();
        for (String claim : STALE_REFRESH_TOKEN_CLAIMS) {
            if (authApi.contains(claim) || summary.contains(claim)) {
                stale.add(claim);
            }
        }
        assertTrue(stale.isEmpty(),
                "Stale refresh-token claims remain:\n  " + String.join("\n  ", stale));
    }

    @Test
    @DisplayName("event docs describe outbox consumers, not ApplicationEventPublisher fan-out")
    void eventDocsDescribeDurableConsumers() throws IOException {
        String systemDesign = read("docs/01-architecture/system-design.md");
        String eventFlow = read("docs/01-architecture/event-flow.md");

        assertTrue(systemDesign.contains("OutboxConsumer"),
                "system-design must describe OutboxConsumer delivery");
        assertTrue(eventFlow.contains("OutboxConsumer"),
                "event-flow must describe OutboxConsumer delivery");
        assertTrue(eventFlow.contains("outbox_deliveries"),
                "event-flow must explain per-consumer delivery records");

        List<String> stale = List.of(
                "publishes from outbox → ApplicationEventPublisher",
                "ApplicationEventPublisher.publishEvent(event)",
                "Publish to ApplicationEventPublisher",
                "Publish domain events via ApplicationEventPublisher"
        );
        for (String claim : stale) {
            assertFalse(systemDesign.contains(claim),
                    "system-design still claims: " + claim);
            assertFalse(eventFlow.contains(claim),
                    "event-flow still claims: " + claim);
        }
    }

    private Stream<Path> documentationFiles() throws IOException {
        return Stream.concat(
                Stream.of(ROOT.resolve("README.md"), ROOT.resolve("README.es.md")),
                Files.walk(ROOT.resolve("docs")));
    }

    private long countSql(Path directory) throws IOException {
        try (Stream<Path> paths = Files.list(directory)) {
            return paths.filter(path -> path.toString().endsWith(".sql")).count();
        }
    }

    private void scanFor(Path path, Pattern pattern, List<String> violations) {
        try {
            List<String> lines = Files.readAllLines(path);
            for (int i = 0; i < lines.size(); i++) {
                if (pattern.matcher(lines.get(i)).find()) {
                    violations.add(ROOT.relativize(path) + ":" + (i + 1));
                }
            }
        } catch (IOException e) {
            violations.add(ROOT.relativize(path) + ": could not be read: " + e.getMessage());
        }
    }

    private String read(String relative) throws IOException {
        return Files.readString(ROOT.resolve(relative));
    }

    private String readQuietly(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            return "";
        }
    }
}

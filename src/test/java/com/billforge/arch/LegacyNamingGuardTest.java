package com.billforge.arch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cheap regression guard for documentation and naming drift.
 *
 * The evaluation found legacy project names and Colombia-specific examples in
 * docs and code. This test fails if any of them reappear. It deliberately has
 * no Spring context so it runs in seconds without Docker.
 */
@DisplayName("Legacy naming guard")
class LegacyNamingGuardTest {

    private static final String LEGACY_APP = "MultiTenant" + "BillingSystem";
    private static final String LEGACY_DB = "multitenant_" + "billing_prod";
    private static final String LEGACY_TITLE = "Multi-Tenant " + "Billing System";
    private static final String LEGACY_PHONE = "+5" + "7-";

    private static final List<String> BANNED = List.of(
            LEGACY_APP,
            LEGACY_DB,
            LEGACY_TITLE,
            LEGACY_PHONE,
            "Calle " + "100 #15-20"
    );

    private static final Pattern STANDALONE_NIT = Pattern.compile("\\bNIT\\b");

    @Test
    @DisplayName("no legacy project names or Colombia-only examples remain")
    void noLegacyNamesOrLocalExamples() throws IOException {
        Path root = Path.of("").toAbsolutePath();
        List<String> violations = new ArrayList<>();

        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile)
                    .filter(this::isScannedFile)
                    .forEach(path -> scan(path, root, violations));
        }

        assertTrue(violations.isEmpty(),
                "Legacy names/examples found:\n  " + String.join("\n  ", violations));
    }

    private boolean isScannedFile(Path path) {
        String relative = path.toString().replace('\\', '/');
        if (relative.contains("/target/") || relative.contains("/.git/")
                || relative.contains("/node_modules/")) {
            return false;
        }
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".md")
                || name.endsWith(".java")
                || name.endsWith(".yml")
                || name.endsWith(".yaml")
                || name.endsWith(".sql")
                || name.endsWith(".html")
                || name.equals("dockerfile")
                || name.equals("pom.xml");
    }

    private void scan(Path path, Path root, List<String> violations) {
        try {
            List<String> lines = Files.readAllLines(path);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                for (String banned : BANNED) {
                    if (line.contains(banned)) {
                        violations.add(root.relativize(path) + ":" + (i + 1) + " contains '" + banned + "'");
                    }
                }
                if (STANDALONE_NIT.matcher(line).find()) {
                    violations.add(root.relativize(path) + ":" + (i + 1) + " contains a standalone legacy tax-id token");
                }
            }
        } catch (IOException e) {
            violations.add(root.relativize(path) + ": could not be read: " + e.getMessage());
        }
    }
}

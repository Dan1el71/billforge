package com.billforge.arch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Filesystem-only checks for the operational assets that cannot be executed
 * without Docker or a Kubernetes cluster.
 */
@DisplayName("Operational assets")
class OperationalAssetsTest {

    private static final Path ROOT = Path.of("").toAbsolutePath();

    @Test
    @DisplayName("Prometheus expands the management token from the environment")
    void prometheusExpandsManagementToken() throws IOException {
        String prometheus = read("prometheus/prometheus.yml");
        String compose = read("docker-compose.yml");
        String observability = read("docs/10-non-functional/observability.md");

        assertTrue(prometheus.contains("${MANAGEMENT_METRICS_TOKEN}"),
                "prometheus.yml must read the token from the environment");
        assertTrue(compose.contains("--config.expand-env"),
                "docker-compose must start Prometheus with --config.expand-env");
        assertTrue(compose.contains("--config.file=/etc/prometheus/prometheus.yml"),
                "the explicit Prometheus config file must be preserved");
        assertTrue(observability.contains("--config.expand-env"),
                "observability docs must explain the token expansion requirement");
    }

    @Test
    @DisplayName("Helm chart contains the deployment, service, config and probes")
    void helmChartHasRequiredManifests() throws IOException {
        String chart = read("deploy/helm/billforge/Chart.yaml");
        String values = read("deploy/helm/billforge/values.yaml");
        String deployment = read("deploy/helm/billforge/templates/deployment.yaml");
        String service = read("deploy/helm/billforge/templates/service.yaml");
        String configMap = read("deploy/helm/billforge/templates/configmap.yaml");
        String hpa = read("deploy/helm/billforge/templates/hpa.yaml");

        assertTrue(chart.contains("name: billforge"));
        assertTrue(values.contains("existingSecret:"));
        assertTrue(values.contains("autoscaling:"));
        assertTrue(deployment.contains("livenessProbe:"));
        assertTrue(deployment.contains("readinessProbe:"));
        assertTrue(deployment.contains("startupProbe:"));
        assertTrue(deployment.contains("resources:"));
        assertTrue(deployment.contains("secretRef:"));
        assertTrue(deployment.contains("securityContext:"));
        assertTrue(service.contains("kind: Service"));
        assertTrue(configMap.contains("kind: ConfigMap"));
        assertTrue(hpa.contains("kind: HorizontalPodAutoscaler"));
        assertTrue(hpa.contains("autoscaling/v2"));
    }

    @Test
    @DisplayName("CI lints and renders the chart without a cluster")
    void ciRendersHelmChart() throws IOException {
        String ci = read(".github/workflows/ci.yml");

        assertTrue(ci.contains("helm lint"), "CI must run helm lint");
        assertTrue(ci.contains("helm template"), "CI must render the chart");
        assertTrue(ci.contains("--strict"), "helm lint must fail on warnings");
        assertFalse(ci.contains("kubectl apply"),
                "CI must not require a Kubernetes cluster");
    }

    @Test
    @DisplayName("the operations runbook covers provisioning, backup and migrations")
    void runbookCoversCoreOperations() throws IOException {
        String runbook = read("docs/13-operations/runbook.md");

        assertTrue(runbook.contains("## 1. Tenant provisioning"));
        assertTrue(runbook.contains("## 2. Backup and restore"));
        assertTrue(runbook.contains("## 3. Migrations"));
        assertTrue(runbook.toLowerCase().contains("pg_dump"));
        assertTrue(runbook.toLowerCase().contains("pg_restore"));
        assertTrue(runbook.contains("TENANT_MIGRATE_ON_STARTUP"));
        assertTrue(runbook.contains("pre-production"),
                "the runbook must state that it has not been rehearsed");
    }

    private String read(String relative) throws IOException {
        return Files.readString(ROOT.resolve(relative));
    }
}

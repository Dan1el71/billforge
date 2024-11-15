package com.billforge.support;

import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.boot.test.util.TestPropertyValues;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Starts the PostgreSQL 16 and Redis 7 containers used by every Spring
 * integration test and injects their coordinates as high-priority properties.
 *
 * Registered through {@code META-INF/spring.factories}, so no test needs to
 * duplicate the container lifecycle. Containers are static and reused across
 * Spring contexts in the same JVM.
 *
 * Requirements: a working Docker daemon. Integration tests are therefore run in
 * CI (GitHub Actions provides Docker); pure unit tests do not load this class.
 */
public class TestContainersInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("billforge_test")
                    .withUsername("billforge_test_user")
                    .withPassword("test");

    private static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);

    private static boolean started;

    @Override
    public void initialize(ConfigurableApplicationContext applicationContext) {
        startContainers();

        TestPropertyValues.of(
                "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword(),
                "spring.datasource.driver-class-name=org.postgresql.Driver",
                "spring.data.redis.host=" + REDIS.getHost(),
                "spring.data.redis.port=" + REDIS.getMappedPort(6379)
        ).applyTo(applicationContext.getEnvironment());
    }

    private static synchronized void startContainers() {
        if (started) {
            return;
        }
        if (!DockerClientFactory.instance().isDockerAvailable()) {
            throw new IllegalStateException(
                    "Docker is required for Spring integration tests (Testcontainers). " +
                    "Run targeted unit tests instead, e.g. " +
                    "./mvnw -Dtest=ProrationServiceTest test");
        }
        POSTGRES.start();
        REDIS.start();
        started = true;
    }
}

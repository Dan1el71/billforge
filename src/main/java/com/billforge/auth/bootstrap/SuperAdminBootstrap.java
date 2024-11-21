package com.billforge.auth.bootstrap;

import com.billforge.auth.entity.PlatformAdmin;
import com.billforge.auth.repository.PlatformAdminRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;

/**
 * Creates the first platform administrator from environment variables.
 *
 * There is deliberately no seeded default credential. If bootstrap is enabled
 * the operator must provide {@code SUPERADMIN_EMAIL} and a strong
 * {@code SUPERADMIN_PASSWORD}; the account is created with
 * {@code mustChangePassword = true} and the JWT filter blocks every admin
 * endpoint until the password has been rotated.
 *
 * Idempotent: if the email already exists the existing password is left
 * untouched (never silently overwritten by a later deployment).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SuperAdminBootstrap implements ApplicationRunner {

    private static final int MIN_PASSWORD_LENGTH = 12;

    private final PlatformAdminRepository platformAdminRepository;
    private final PasswordEncoder passwordEncoder;

    @Value("${app.superadmin.bootstrap.enabled:false}")
    private boolean enabled;

    @Value("${app.superadmin.bootstrap.email:}")
    private String email;

    @Value("${app.superadmin.bootstrap.password:}")
    private String password;

    @Value("${app.superadmin.bootstrap.name:Platform Administrator}")
    private String name;

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("Super admin bootstrap disabled - no platform admin will be created");
            return;
        }

        if (!StringUtils.hasText(email) || !StringUtils.hasText(password)) {
            throw new IllegalStateException(
                    "Super admin bootstrap is enabled but SUPERADMIN_EMAIL or SUPERADMIN_PASSWORD is missing");
        }
        validatePassword(password);

        String normalizedEmail = email.trim().toLowerCase(java.util.Locale.ROOT);
        if (platformAdminRepository.findByEmail(normalizedEmail).isPresent()) {
            log.info("Super admin bootstrap skipped - {} already exists", normalizedEmail);
            return;
        }

        PlatformAdmin admin = PlatformAdmin.builder()
                .email(normalizedEmail)
                .password(passwordEncoder.encode(password))
                .name(name)
                .role("SUPER_ADMIN")
                .active(true)
                .mustChangePassword(true)
                .createdAt(Instant.now())
                .build();

        platformAdminRepository.save(admin);
        log.warn("Bootstrapped platform admin {}. A password change is required before use.",
                normalizedEmail);
    }

    private void validatePassword(String rawPassword) {
        boolean strongEnough = rawPassword.length() >= MIN_PASSWORD_LENGTH
                && rawPassword.chars().anyMatch(Character::isUpperCase)
                && rawPassword.chars().anyMatch(Character::isLowerCase)
                && rawPassword.chars().anyMatch(Character::isDigit);
        if (!strongEnough) {
            throw new IllegalStateException(
                    "SUPERADMIN_PASSWORD must be at least " + MIN_PASSWORD_LENGTH +
                    " characters and contain upper case, lower case and a digit");
        }
    }
}

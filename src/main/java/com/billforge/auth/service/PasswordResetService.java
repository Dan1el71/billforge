package com.billforge.auth.service;

import com.billforge.auth.entity.User;
import com.billforge.tenant.entity.Tenant;
import com.billforge.shared.enums.notification.NotificationEvent;
import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.shared.event.auth.AuthNotificationEvent;
import com.billforge.shared.event.audit.AuditLogEvent;
import com.billforge.shared.enums.audit.AuditAction;
import com.billforge.shared.enums.audit.AuditEntityType;
import com.billforge.shared.exception.AuthException;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.auth.repository.UserRepository;
import com.billforge.tenant.service.TenantService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Handles the forgot-password / reset-password flow.
 *
 * Token storage strategy:
 *   - Tokens are stored in Redis, NOT in the DB - no schema change needed.
 *   - Key format: "pwd_reset:{tenantSlug}:{sha256(token)}"
 *   - TTL: 15 minutes (configurable via app.password-reset.token-ttl-minutes)
 *   - The value is the userId. The token is never part of the key in clear
 *     text and cannot be used as a Redis glob pattern.
 *
 * Security properties:
 *   - Silent on unknown email - never reveals whether an account exists
 *   - Tokens must be UUIDs; wildcard characters are rejected before Redis
 *   - Token is single-use - Redis GETDEL consumes it atomically
 *   - A new request invalidates the previous token for that user through a
 *     deterministic pointer key (no KEYS/SCAN over the keyspace)
 *
 * TenantContext threading:
 *   - forgotPassword() → public schema only (finds tenant + user email) - no TenantContext needed
 *   - resetPassword()  → must set TenantContext before the transactional write
 *     - same rule as all other tenant-schema writes in this project. The write
 *     runs through TransactionTemplate because calling a @Transactional method
 *     on the same bean would bypass Spring's proxy.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PasswordResetService {

    private static final String KEY_PREFIX = "pwd_reset:";
    private static final String ACTIVE_KEY_PREFIX = "pwd_reset_active:";

    /**
     * Tokens issued by this service are UUID v4 values. Validating the exact
     * shape rejects "*", "?", "[...]" and any other glob metacharacter before
     * it reaches Redis.
     */
    private static final Pattern TOKEN_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-4[0-9a-fA-F]{3}-"
                    + "[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$");

    private final TenantService tenantService;
    private final UserRepository userRepository;
    private final SlugCacheService slugCacheService;
    private final SchemaCacheService schemaCacheService;
    private final StringRedisTemplate redisTemplate;
    private final PasswordEncoder passwordEncoder;
    private final OutboxEventPublisher outboxEventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final RefreshTokenService refreshTokenService;
    private final TokenVersionCacheService tokenVersionCacheService;

    @Value("${app.password-reset.token-ttl-minutes}")
    private long tokenTtlMinutes;

    @Value("${app.frontend-url}")
    private String frontendUrl;

    // ── Forgot password ───────────────────────────────────────────────────────

    /**
     * Initiates a password reset flow for the given email within a specific tenant.
     *
     * Always returns 200 OK regardless of whether the email exists - prevents
     * email enumeration. The reset link is sent to the email if found.
     */
    public void requestPasswordReset(String tenantSlug, String email) {
        log.info("Password reset requested for tenantSlug={}, email={}", tenantSlug, email);

        // Resolve tenantId from slug
        Long tenantId = slugCacheService.resolveTenantId(tenantSlug);

        Tenant tenant = tenantService.getTenantById(tenantId);

        // Set TenantContext to query the tenant's user table
        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(tenant.getSchemaName());
        try {
            userRepository.findByEmail(email).ifPresent(user -> {
                String token = UUID.randomUUID().toString();
                String tokenHash = hashToken(token);
                String redisKey = buildKey(tenantSlug, tokenHash);
                String activeKey = buildActiveKey(tenantSlug, user.getId());

                // Invalidate the previous token for this user, if any. This is a
                // deterministic GETDEL + DEL; it never scans the Redis keyspace.
                invalidatePreviousToken(tenantSlug, user.getId());

                redisTemplate.opsForValue().set(
                        redisKey,
                        String.valueOf(user.getId()),
                        tokenTtlMinutes,
                        TimeUnit.MINUTES
                );
                redisTemplate.opsForValue().set(
                        activeKey,
                        tokenHash,
                        tokenTtlMinutes,
                        TimeUnit.MINUTES
                );

                String resetLink = frontendUrl + "/reset-password"
                        + "?token=" + token
                        + "&slug=" + tenantSlug;

                firePasswordResetEmail(user, tenant, resetLink);

                log.info("Password reset token issued for userId={}, tenantSlug={}", user.getId(), tenantSlug);
            });
        } finally {
            TenantContext.clear();
        }

        // Always logs success - never reveals whether email was found
        log.info("Password reset flow completed for tenantSlug={} (email presence not disclosed)", tenantSlug);
    }

    // ── Reset password ────────────────────────────────────────────────────────

    /**
     * Validates the reset token and updates the user's password.
     *
     * The token is validated against the UUID pattern and looked up through a
     * deterministic SHA-256 key. GETDEL makes the token single-use: two
     * concurrent requests cannot both consume it.
     */
    public void resetPassword(String tenantSlug, String token, String newPassword, String ipAddress, String deviceInfo) {
        log.info("Password reset attempt for tenantSlug={}", tenantSlug);

        if (!isValidTokenFormat(token)) {
            throw AuthException.resetTokenInvalid();
        }

        // Resolve tenantId from slug
        Long tenantId = slugCacheService.resolveTenantId(tenantSlug);
        Tenant tenant = tenantService.getTenantById(tenantId);

        String tokenHash = hashToken(token);
        String redisKey = buildKey(tenantSlug, tokenHash);

        // Atomic single-use consumption. Missing means invalid or expired.
        String storedUserId = redisTemplate.opsForValue().getAndDelete(redisKey);
        if (storedUserId == null) {
            throw AuthException.resetTokenInvalid();
        }

        Long userId;
        try {
            userId = Long.valueOf(storedUserId);
        } catch (NumberFormatException e) {
            log.warn("Corrupt password reset value for tenantSlug={}", tenantSlug);
            throw AuthException.resetTokenInvalid();
        }

        // The pointer is only cleanup; a failed delete must not prevent the
        // password write after the token has already been consumed.
        try {
            String activeKey = buildActiveKey(tenantSlug, userId);
            String activeHash = redisTemplate.opsForValue().get(activeKey);
            if (tokenHash.equals(activeHash)) {
                redisTemplate.delete(activeKey);
            }
        } catch (Exception e) {
            log.warn("Could not clear active reset pointer for userId={}: {}", userId, e.getMessage());
        }

        // TenantContext must be set before the transactional write
        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(tenant.getSchemaName());
        try {
            transactionTemplate.executeWithoutResult(status ->
                    updateUserPassword(userId, newPassword, tenant, ipAddress, deviceInfo));
        } finally {
            TenantContext.clear();
        }

        log.info("Password reset successful for userId={}, tenantSlug={}", userId, tenantSlug);
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private void updateUserPassword(Long userId, String newPassword, Tenant tenant, String ipAddress, String deviceInfo) {
        User user = userRepository.findById(userId)
                .orElseThrow(AuthException::invalidCredentials);

        user.setPassword(passwordEncoder.encode(newPassword));
        userRepository.save(user);

        // A reset is a credential change: invalidate access tokens (version
        // bump clears the cache) and every refresh token for this user.
        tokenVersionCacheService.incrementTokenVersion(tenant.getSchemaName(), userId);
        refreshTokenService.revokeAllUserTokens(user);

        outboxEventPublisher.save(AuthNotificationEvent.builder()
                .eventType(NotificationEvent.PASSWORD_CHANGED)
                .recipientEmail(user.getEmail())
                .recipientName(user.getName())
                .ipAddress(ipAddress)
                .deviceInfo(deviceInfo)
                .tenantName(tenant.getName())
                .eventTime(Instant.now())
                .build(), "User", user.getId());

        outboxEventPublisher.save(AuditLogEvent.builder()
                .action(AuditAction.PASSWORD_CHANGED)
                .entityType(AuditEntityType.USER)
                .entityId(user.getId())
                .entityName(user.getEmail())
                .whoUserId(user.getId())
                .whoUserEmail(user.getEmail())
                .whoUserName(user.getName())
                .contextTenantId(tenant.getId())
                .contextTenantName(tenant.getName())
                .contextIpAddress(ipAddress)
                .contextUserAgent(deviceInfo)
                .description("Password reset via email link")
                .module("AUTH")
                .build(), "User", user.getId());
    }

    private void firePasswordResetEmail(User user, Tenant tenant, String resetLink) {
        try {
            outboxEventPublisher.save(AuthNotificationEvent.builder()
                    .eventType(NotificationEvent.PASSWORD_RESET_REQUESTED)
                    .recipientEmail(user.getEmail())
                    .recipientName(user.getName())
                    .tenantName(tenant.getName())
                    .resetLink(resetLink)
                    .eventTime(Instant.now())
                    .build(), "User", user.getId());
        } catch (Exception e) {
            // Notification failure must never prevent the token from being issued
            log.warn("Failed to send password reset email for userId={}: {}", user.getId(), e.getMessage());
        }
    }

    private void invalidatePreviousToken(String tenantSlug, Long userId) {
        String previousHash = redisTemplate.opsForValue()
                .getAndDelete(buildActiveKey(tenantSlug, userId));
        // The pointer stores a hash and is written only by this service; the
        // format check defends against a corrupted value becoming a key.
        if (previousHash != null && previousHash.matches("^[0-9a-f]{64}$")) {
            redisTemplate.delete(buildKey(tenantSlug, previousHash));
        }
    }

    private boolean isValidTokenFormat(String token) {
        return token != null && TOKEN_PATTERN.matcher(token).matches();
    }

    private String buildKey(String tenantSlug, String tokenHash) {
        return KEY_PREFIX + tenantSlug + ":" + tokenHash;
    }

    private String buildActiveKey(String tenantSlug, Long userId) {
        return ACTIVE_KEY_PREFIX + tenantSlug + ":" + userId;
    }

    private static String hashToken(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(token.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}

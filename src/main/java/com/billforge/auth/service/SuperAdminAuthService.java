package com.billforge.auth.service;

import com.billforge.admin.repository.AuditLogRepository;
import com.billforge.auth.dto.auth.AuthResponse;
import com.billforge.auth.dto.auth.ChangePasswordRequest;
import com.billforge.auth.dto.auth.TokenPair;
import com.billforge.auth.entity.PlatformAdmin;
import com.billforge.admin.entity.AuditLog;
import com.billforge.shared.enums.audit.AuditAction;
import com.billforge.shared.enums.audit.AuditEntityType;
import com.billforge.shared.exception.AuthException;
import com.billforge.auth.repository.PlatformAdminRepository;
import com.billforge.auth.security.JwtTokenProvider;
import com.billforge.shared.util.CookieUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class SuperAdminAuthService {

    private static final String REFRESH_KEY_PREFIX = "super_admin_refresh:";
    private static final String REFRESH_INDEX_PREFIX = "super_admin_refresh_index:";

    private final PlatformAdminRepository platformAdminRepository;
    private final JwtTokenProvider jwtTokenProvider;
    private final PasswordEncoder passwordEncoder;
    private final org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;
    private final AuditLogRepository auditLogRepository;
    private final CookieUtils cookieUtils;

    public AuthResponse login(String email, String password) {
        log.info("SUPER_ADMIN login attempt for: {}", email);

        PlatformAdmin admin = platformAdminRepository.findByEmail(email)
                .orElseThrow(AuthException::invalidCredentials);

        if (!admin.isActive()) {
            throw AuthException.inactiveUser();
        }

        if (!passwordEncoder.matches(password, admin.getPassword())) {
            throw AuthException.invalidCredentials();
        }

        TokenPair tokens = generateAdminTokens(admin);

        auditLogRepository.save(AuditLog.builder()
                .whatAction(AuditAction.LOGIN)
                .whereEntityType(AuditEntityType.USER)
                .whereEntityId(admin.getId())
                .whereEntityName(admin.getEmail())
                .whoUserId(admin.getId())
                .whoUserEmail(admin.getEmail())
                .whoUserName(admin.getName())
                .whoRole("SUPER_ADMIN")
                .contextTenantName("PLATFORM")
                .description("Super admin logged in")
                .module("ADMIN_AUTH")
                .severity("INFO")
                .build());

        log.info("SUPER_ADMIN login successful for: {}", email);

        return AuthResponse.forSuperAdmin(
                jwtTokenProvider.getJwtExpiration() / 1000,
                Instant.now(),
                admin.getId(),
                admin.getEmail(),
                false
        );
    }

    public AuthResponse adminLogin(String email, String password, HttpServletResponse response) {
        log.info("SUPER_ADMIN login with cookie handling for: {}", email);

        PlatformAdmin admin = platformAdminRepository.findByEmail(email)
                .orElseThrow(AuthException::invalidCredentials);

        if (!admin.isActive()) {
            throw AuthException.inactiveUser();
        }

        if (!passwordEncoder.matches(password, admin.getPassword())) {
            throw AuthException.invalidCredentials();
        }

        TokenPair tokens = generateAdminTokens(admin);

        cookieUtils.addAdminAuthCookies(response, tokens.getAccessToken(), tokens.getRefreshToken());

        auditLogRepository.save(AuditLog.builder()
                .whatAction(AuditAction.LOGIN)
                .whereEntityType(AuditEntityType.USER)
                .whereEntityId(admin.getId())
                .whereEntityName(admin.getEmail())
                .whoUserId(admin.getId())
                .whoUserEmail(admin.getEmail())
                .whoUserName(admin.getName())
                .whoRole("SUPER_ADMIN")
                .contextTenantName("PLATFORM")
                .description("Super admin logged in with cookies")
                .module("ADMIN_AUTH")
                .severity("INFO")
                .build());

        log.info("SUPER_ADMIN login successful with cookie handling for: {}", email);

        return AuthResponse.forSuperAdmin(
                jwtTokenProvider.getJwtExpiration() / 1000,
                Instant.now(),
                admin.getId(),
                admin.getEmail(),
                false
        );
    }

    public TokenPair loginForTokens(String email, String password) {
        PlatformAdmin admin = platformAdminRepository.findByEmail(email)
                .orElseThrow(AuthException::invalidCredentials);
        if (!admin.isActive()) throw AuthException.inactiveUser();
        if (!passwordEncoder.matches(password, admin.getPassword())) throw AuthException.invalidCredentials();
        return generateAdminTokens(admin);
    }

    public AuthResponse refreshAdminToken(String rawRefreshToken) {
        log.info("SUPER_ADMIN refresh token attempt.");

        String redisKey = REFRESH_KEY_PREFIX + rawRefreshToken;
        String adminIdStr = stringRedisTemplate.opsForValue().get(redisKey);

        if (adminIdStr == null) {
            throw AuthException.invalidCredentials();
        }

        Long adminId = Long.parseLong(adminIdStr);
        PlatformAdmin admin = platformAdminRepository.findById(adminId)
                .orElseThrow(AuthException::invalidCredentials);

        revokeAdminRefreshToken(rawRefreshToken, adminId);
        TokenPair newTokens = generateAdminTokens(admin);

        auditLogRepository.save(AuditLog.builder()
                .whatAction(AuditAction.LOGIN)
                .whereEntityType(AuditEntityType.USER)
                .whereEntityId(admin.getId())
                .whereEntityName(admin.getEmail())
                .whoUserId(admin.getId())
                .whoUserEmail(admin.getEmail())
                .whoUserName(admin.getName())
                .whoRole("SUPER_ADMIN")
                .contextTenantName("PLATFORM")
                .description("Super admin token refreshed")
                .module("ADMIN_AUTH")
                .severity("INFO")
                .build());

        log.info("SUPER_ADMIN refresh successful for: {}", admin.getEmail());

        return AuthResponse.forSuperAdmin(
                jwtTokenProvider.getJwtExpiration() / 1000,
                Instant.now(),
                admin.getId(),
                admin.getEmail(),
                false
        );
    }

    public TokenPair refreshAdminTokenForTokens(String rawRefreshToken) {
        String redisKey = REFRESH_KEY_PREFIX + rawRefreshToken;
        String adminIdStr = stringRedisTemplate.opsForValue().get(redisKey);
        if (adminIdStr == null) throw AuthException.invalidCredentials();

        Long adminId = Long.parseLong(adminIdStr);
        PlatformAdmin admin = platformAdminRepository.findById(adminId)
                .orElseThrow(AuthException::invalidCredentials);

        revokeAdminRefreshToken(rawRefreshToken, adminId);
        return generateAdminTokens(admin);
    }

    public AuthResponse adminRefresh(HttpServletRequest httpRequest, HttpServletResponse response) {
        log.info("SUPER_ADMIN refresh with cookie handling");

        String cookieToken = cookieUtils.extractRefreshToken(httpRequest).orElse(null);
        if (!StringUtils.hasText(cookieToken)) {
            throw AuthException.invalidCredentials();
        }

        String redisKey = REFRESH_KEY_PREFIX + cookieToken;
        String adminIdStr = stringRedisTemplate.opsForValue().get(redisKey);

        if (adminIdStr == null) {
            throw AuthException.invalidCredentials();
        }

        Long adminId = Long.parseLong(adminIdStr);
        PlatformAdmin admin = platformAdminRepository.findById(adminId)
                .orElseThrow(AuthException::invalidCredentials);

        revokeAdminRefreshToken(cookieToken, adminId);
        TokenPair newTokens = generateAdminTokens(admin);

        cookieUtils.addAdminAuthCookies(response, newTokens.getAccessToken(), newTokens.getRefreshToken());

        auditLogRepository.save(AuditLog.builder()
                .whatAction(AuditAction.LOGIN)
                .whereEntityType(AuditEntityType.USER)
                .whereEntityId(admin.getId())
                .whereEntityName(admin.getEmail())
                .whoUserId(admin.getId())
                .whoUserEmail(admin.getEmail())
                .whoUserName(admin.getName())
                .whoRole("SUPER_ADMIN")
                .contextTenantName("PLATFORM")
                .description("Super admin token refreshed with cookies")
                .module("ADMIN_AUTH")
                .severity("INFO")
                .build());

        log.info("SUPER_ADMIN refresh successful with cookie handling for: {}", admin.getEmail());

        return AuthResponse.forSuperAdmin(
                jwtTokenProvider.getJwtExpiration() / 1000,
                Instant.now(),
                admin.getId(),
                admin.getEmail(),
                false
        );
    }

    public AuthResponse changePassword(Long adminId,
                                       ChangePasswordRequest request,
                                       HttpServletResponse response) {
        PlatformAdmin admin = platformAdminRepository.findById(adminId)
                .orElseThrow(AuthException::invalidCredentials);

        if (!passwordEncoder.matches(request.getCurrentPassword(), admin.getPassword())) {
            throw AuthException.invalidCredentials();
        }
        if (passwordEncoder.matches(request.getNewPassword(), admin.getPassword())) {
            throw com.billforge.shared.exception.ResourceException.invalid(
                    "New password must differ from the current password");
        }

        admin.setPassword(passwordEncoder.encode(request.getNewPassword()));
        admin.setMustChangePassword(false);
        platformAdminRepository.save(admin);

        // A password change invalidates every existing admin session. The new
        // pair issued below is the only one that survives.
        revokeAllAdminRefreshTokens(admin.getId());

        TokenPair tokens = generateAdminTokens(admin);
        cookieUtils.addAdminAuthCookies(response, tokens.getAccessToken(), tokens.getRefreshToken());

        auditLogRepository.save(AuditLog.builder()
                .whatAction(AuditAction.UPDATE)
                .whereEntityType(AuditEntityType.USER)
                .whereEntityId(admin.getId())
                .whereEntityName(admin.getEmail())
                .whoUserId(admin.getId())
                .whoUserEmail(admin.getEmail())
                .whoUserName(admin.getName())
                .whoRole("SUPER_ADMIN")
                .contextTenantName("PLATFORM")
                .description("Super admin changed password")
                .module("ADMIN_AUTH")
                .severity("INFO")
                .build());

        log.info("SUPER_ADMIN password changed for: {}", admin.getEmail());

        return AuthResponse.forSuperAdmin(
                jwtTokenProvider.getJwtExpiration() / 1000,
                Instant.now(),
                admin.getId(),
                admin.getEmail(),
                false
        );
    }

    /**
     * Logs out a super admin: clears the cookies AND revokes the refresh token
     * server-side. Clearing only the cookie would leave a stolen refresh token
     * usable until its natural expiry.
     */
    public void adminLogout(HttpServletRequest request, HttpServletResponse response) {
        log.info("SUPER_ADMIN logout with cookie clearing and refresh revocation");

        cookieUtils.extractRefreshToken(request).ifPresent(rawToken -> {
            String adminId = stringRedisTemplate.opsForValue()
                    .get(REFRESH_KEY_PREFIX + rawToken);
            if (adminId != null) {
                try {
                    revokeAdminRefreshToken(rawToken, Long.parseLong(adminId));
                } catch (NumberFormatException e) {
                    stringRedisTemplate.delete(REFRESH_KEY_PREFIX + rawToken);
                }
            } else {
                // Remove the key even if it expired between GET and DELETE.
                stringRedisTemplate.delete(REFRESH_KEY_PREFIX + rawToken);
            }
        });

        cookieUtils.clearAdminAuthCookies(response);
    }

    private TokenPair generateAdminTokens(PlatformAdmin admin) {
        String accessToken = jwtTokenProvider.generateSuperAdminToken(admin);
        String refreshToken = java.util.UUID.randomUUID().toString();
        long ttl = jwtTokenProvider.getRefreshExpiration();

        stringRedisTemplate.opsForValue().set(
                REFRESH_KEY_PREFIX + refreshToken,
                String.valueOf(admin.getId()),
                ttl,
                java.util.concurrent.TimeUnit.MILLISECONDS
        );

        // Index the token by admin so a password change can revoke every
        // session without scanning the keyspace.
        String indexKey = REFRESH_INDEX_PREFIX + admin.getId();
        stringRedisTemplate.opsForSet().add(indexKey, refreshToken);
        stringRedisTemplate.expire(indexKey, ttl, java.util.concurrent.TimeUnit.MILLISECONDS);

        return TokenPair.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .build();
    }

    private void revokeAdminRefreshToken(String rawRefreshToken, Long adminId) {
        stringRedisTemplate.delete(REFRESH_KEY_PREFIX + rawRefreshToken);
        stringRedisTemplate.opsForSet().remove(
                REFRESH_INDEX_PREFIX + adminId, rawRefreshToken);
    }

    private void revokeAllAdminRefreshTokens(Long adminId) {
        String indexKey = REFRESH_INDEX_PREFIX + adminId;
        Set<String> tokens = stringRedisTemplate.opsForSet().members(indexKey);
        if (tokens != null) {
            for (String token : tokens) {
                stringRedisTemplate.delete(REFRESH_KEY_PREFIX + token);
            }
        }
        stringRedisTemplate.delete(indexKey);
    }
}

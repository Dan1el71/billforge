package com.billforge.auth;

import com.billforge.admin.repository.AuditLogRepository;
import com.billforge.auth.dto.auth.ChangePasswordRequest;
import com.billforge.auth.entity.PlatformAdmin;
import com.billforge.auth.repository.PlatformAdminRepository;
import com.billforge.auth.security.JwtTokenProvider;
import com.billforge.auth.service.SuperAdminAuthService;
import com.billforge.shared.util.CookieUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Security regression tests for super-admin sessions: logout must revoke the
 * refresh token server-side and a password change must revoke every existing
 * refresh token, not only clear the browser cookies.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("SuperAdminAuthService session revocation")
class SuperAdminAuthServiceTest {

    private static final Long ADMIN_ID = 7L;

    @Mock private PlatformAdminRepository platformAdminRepository;
    @Mock private JwtTokenProvider jwtTokenProvider;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOperations;
    @Mock private SetOperations<String, String> setOperations;
    @Mock private AuditLogRepository auditLogRepository;
    @Mock private CookieUtils cookieUtils;

    private SuperAdminAuthService service;
    private PlatformAdmin admin;

    @BeforeEach
    void setUp() {
        service = new SuperAdminAuthService(
                platformAdminRepository,
                jwtTokenProvider,
                passwordEncoder,
                redisTemplate,
                auditLogRepository,
                cookieUtils);

        admin = PlatformAdmin.builder()
                .email("admin@platform.test")
                .name("Admin")
                .password("old-hash")
                .build();
        ReflectionTestUtils.setField(admin, "id", ADMIN_ID);

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(jwtTokenProvider.getRefreshExpiration()).thenReturn(60_000L);
        when(jwtTokenProvider.generateSuperAdminToken(admin)).thenReturn("access-token");
        when(platformAdminRepository.findById(ADMIN_ID)).thenReturn(Optional.of(admin));
        when(platformAdminRepository.save(admin)).thenReturn(admin);
    }

    @Test
    @DisplayName("logout deletes the refresh key, removes it from the index and clears cookies")
    void logout_revokesRefreshToken() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(cookieUtils.extractRefreshToken(request)).thenReturn(Optional.of("raw-refresh"));
        when(valueOperations.get("super_admin_refresh:raw-refresh"))
                .thenReturn(String.valueOf(ADMIN_ID));

        service.adminLogout(request, response);

        verify(redisTemplate).delete("super_admin_refresh:raw-refresh");
        verify(setOperations).remove("super_admin_refresh_index:" + ADMIN_ID, "raw-refresh");
        verify(cookieUtils).clearAdminAuthCookies(response);
    }

    @Test
    @DisplayName("password change revokes every indexed admin refresh token")
    void changePassword_revokesAllAdminSessions() {
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(passwordEncoder.matches("old-password", "old-hash")).thenReturn(true);
        when(passwordEncoder.matches("new-password", "old-hash")).thenReturn(false);
        when(passwordEncoder.encode("new-password")).thenReturn("new-hash");
        when(setOperations.members("super_admin_refresh_index:" + ADMIN_ID))
                .thenReturn(Set.of("old-a", "old-b"));

        service.changePassword(ADMIN_ID,
                ChangePasswordRequest.builder()
                        .currentPassword("old-password")
                        .newPassword("new-password")
                        .build(),
                response);

        verify(redisTemplate).delete("super_admin_refresh:old-a");
        verify(redisTemplate).delete("super_admin_refresh:old-b");
        verify(redisTemplate).delete("super_admin_refresh_index:" + ADMIN_ID);
        verify(valueOperations).set(
                anyString(), anyString(),
                org.mockito.ArgumentMatchers.eq(60_000L),
                org.mockito.ArgumentMatchers.eq(java.util.concurrent.TimeUnit.MILLISECONDS));
        verify(cookieUtils).addAdminAuthCookies(
                org.mockito.ArgumentMatchers.eq(response),
                org.mockito.ArgumentMatchers.eq("access-token"),
                org.mockito.ArgumentMatchers.anyString());
    }
}

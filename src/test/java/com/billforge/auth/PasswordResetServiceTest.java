package com.billforge.auth;

import com.billforge.auth.entity.User;
import com.billforge.auth.repository.UserRepository;
import com.billforge.auth.service.PasswordResetService;
import com.billforge.auth.service.RefreshTokenService;
import com.billforge.auth.service.SchemaCacheService;
import com.billforge.auth.service.SlugCacheService;
import com.billforge.auth.service.TokenVersionCacheService;
import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.shared.event.DomainEvent;
import com.billforge.shared.event.auth.AuthNotificationEvent;
import com.billforge.shared.exception.AuthException;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Regression tests for the password reset token.
 *
 * The previous implementation built a Redis glob with the raw token
 * ("pwd_reset:{slug}:*:{token}"), so "*" or "?" matched another user's pending
 * reset key and allowed account takeover. The token must be validated as a
 * UUID and looked up through a deterministic SHA-256 key.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("PasswordResetService token handling")
class PasswordResetServiceTest {

    private static final String SLUG = "acme";
    private static final Long TENANT_ID = 1L;
    private static final Long USER_ID = 42L;
    private static final String VALID_TOKEN = "3f2504e0-4f89-41d3-9a0c-0305e82c3301";

    @Mock private TenantService tenantService;
    @Mock private UserRepository userRepository;
    @Mock private SlugCacheService slugCacheService;
    @Mock private SchemaCacheService schemaCacheService;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOperations;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private OutboxEventPublisher outboxEventPublisher;
    @Mock private RefreshTokenService refreshTokenService;
    @Mock private TokenVersionCacheService tokenVersionCacheService;

    private PasswordResetService passwordResetService;
    private Tenant tenant;
    private User user;

    @BeforeEach
    void setUp() {
        TransactionTemplate transactionTemplate = new TransactionTemplate(
                mock(PlatformTransactionManager.class));

        passwordResetService = new PasswordResetService(
                tenantService,
                userRepository,
                slugCacheService,
                schemaCacheService,
                redisTemplate,
                passwordEncoder,
                outboxEventPublisher,
                transactionTemplate,
                refreshTokenService,
                tokenVersionCacheService);

        ReflectionTestUtils.setField(passwordResetService, "tokenTtlMinutes", 15L);
        ReflectionTestUtils.setField(passwordResetService, "frontendUrl", "https://app.test");

        tenant = Tenant.builder()
                .name("Acme")
                .schemaName("tenant_1")
                .slug(SLUG)
                .build();
        ReflectionTestUtils.setField(tenant, "id", TENANT_ID);

        user = User.builder()
                .email("owner@acme.test")
                .name("Owner")
                .password("old")
                .build();
        ReflectionTestUtils.setField(user, "id", USER_ID);

        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(slugCacheService.resolveTenantId(SLUG)).thenReturn(TENANT_ID);
        when(tenantService.getTenantById(TENANT_ID)).thenReturn(tenant);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("wildcard tokens are rejected before touching Redis")
    void wildcardTokens_rejectedWithoutRedisLookup() {
        for (String token : new String[]{"*", "?", "[a]", "pwd_reset:*"}) {
            assertThrows(AuthException.class, () -> passwordResetService.resetPassword(
                    SLUG, token, "NewPassword1!", "127.0.0.1", "test"));

            verifyNoInteractions(redisTemplate);
            verifyNoInteractions(slugCacheService);
            verifyNoInteractions(userRepository);
        }
    }

    @Test
    @DisplayName("a valid token is consumed once and updates exactly one user")
    void validToken_isSingleUse() {
        String expectedKey = "pwd_reset:" + SLUG + ":" + sha256(VALID_TOKEN);
        String activeKey = "pwd_reset_active:" + SLUG + ":" + USER_ID;

        when(valueOperations.getAndDelete(expectedKey))
                .thenReturn(String.valueOf(USER_ID))
                .thenReturn(null);
        when(valueOperations.get(activeKey)).thenReturn(sha256(VALID_TOKEN));
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        when(passwordEncoder.encode("NewPassword1!")).thenReturn("encoded-new-password");

        passwordResetService.resetPassword(
                SLUG, VALID_TOKEN, "NewPassword1!", "127.0.0.1", "test");

        assertEquals("encoded-new-password", user.getPassword());
        verify(userRepository).save(user);
        verify(refreshTokenService).revokeAllUserTokens(user);
        verify(tokenVersionCacheService).incrementTokenVersion("tenant_1", USER_ID);
        verify(valueOperations, times(1)).getAndDelete(expectedKey);
        verify(redisTemplate, never()).keys(anyString());
        verify(outboxEventPublisher, times(2)).save(any(DomainEvent.class), anyString(), any());

        // Replaying the same token cannot reset the password a second time.
        assertThrows(AuthException.class, () -> passwordResetService.resetPassword(
                SLUG, VALID_TOKEN, "AnotherPassword1!", "127.0.0.1", "test"));

        verify(userRepository, times(1)).save(user);
        assertEquals("encoded-new-password", user.getPassword());
    }

    @Test
    @DisplayName("request stores only a hash and never scans the keyspace")
    void request_storesHashedDeterministicKeyWithTtl() {
        when(userRepository.findByEmail("owner@acme.test")).thenReturn(Optional.of(user));

        passwordResetService.requestPasswordReset(SLUG, "owner@acme.test");

        ArgumentCaptor<String> keyCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> valueCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations, times(2)).set(
                keyCaptor.capture(), valueCaptor.capture(), eq(15L), eq(TimeUnit.MINUTES));

        String tokenKey = keyCaptor.getAllValues().get(0);
        String activeKey = keyCaptor.getAllValues().get(1);
        assertTrue(tokenKey.matches("^pwd_reset:acme:[0-9a-f]{64}$"),
                "token key must be deterministic and hashed: " + tokenKey);
        assertEquals(String.valueOf(USER_ID), valueCaptor.getAllValues().get(0));
        assertEquals("pwd_reset_active:acme:" + USER_ID, activeKey);
        verify(redisTemplate, never()).keys(anyString());
        verify(redisTemplate, never()).scan(any());

        // The raw token is only present in the link sent to the user.
        ArgumentCaptor<DomainEvent> eventCaptor = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outboxEventPublisher).save(eventCaptor.capture(), anyString(), any());
        AuthNotificationEvent event = (AuthNotificationEvent) eventCaptor.getValue();
        String token = event.getResetLink().replaceAll(".*token=([^&]+).*", "$1");
        assertEquals("pwd_reset:acme:" + sha256(token), tokenKey);
    }

    private static String sha256(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    digest.digest(token.toLowerCase().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

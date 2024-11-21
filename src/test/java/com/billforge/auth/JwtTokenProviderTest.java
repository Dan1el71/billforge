package com.billforge.auth;

import com.billforge.auth.entity.PlatformAdmin;
import com.billforge.auth.security.JwtTokenProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The signature alone does not identify a trusted token. Tokens minted by a
 * different issuer or for another audience must be rejected even if they were
 * signed with the same secret.
 */
@DisplayName("JwtTokenProvider issuer and audience")
class JwtTokenProviderTest {

    private static final String ISSUER = "billforge-test";
    private static final String AUDIENCE = "billforge-api-test";

    private JwtTokenProvider provider;
    private String token;

    @BeforeEach
    void setUp() {
        provider = new JwtTokenProvider();
        ReflectionTestUtils.setField(provider, "jwtSecret",
                Base64.getEncoder().encodeToString(new byte[64]));
        ReflectionTestUtils.setField(provider, "jwtExpiration", 60_000L);
        ReflectionTestUtils.setField(provider, "refreshExpiration", 120_000L);
        ReflectionTestUtils.setField(provider, "issuer", ISSUER);
        ReflectionTestUtils.setField(provider, "audience", AUDIENCE);

        token = provider.generateToken(7L, 42L, 3L, 1L);
    }

    @Test
    @DisplayName("accepts a token with the expected issuer and audience")
    void validToken_accepted() {
        assertTrue(provider.validateToken(token));
        assertEquals(7L, provider.getUserIdFromToken(token));
        assertEquals(42L, provider.getTenantIdFromToken(token));
    }

    @Test
    @DisplayName("rejects a token signed with the same secret but another issuer")
    void wrongIssuer_rejected() {
        ReflectionTestUtils.setField(provider, "issuer", "another-issuer");

        assertFalse(provider.validateToken(token));
    }

    @Test
    @DisplayName("rejects a token signed with the same secret but another audience")
    void wrongAudience_rejected() {
        ReflectionTestUtils.setField(provider, "audience", "another-audience");

        assertFalse(provider.validateToken(token));
    }

    @Test
    @DisplayName("super-admin tokens also carry issuer and audience")
    void superAdminToken_validated() {
        PlatformAdmin admin = PlatformAdmin.builder()
                .id(1L)
                .email("admin@platform.test")
                .name("Admin")
                .password("hash")
                .role("SUPER_ADMIN")
                .active(true)
                .build();

        String adminToken = provider.generateSuperAdminToken(admin);

        assertTrue(provider.validateToken(adminToken));
        assertTrue(provider.isSuperAdminToken(
                provider.getClaimFromToken(adminToken, claims -> claims)));
    }
}

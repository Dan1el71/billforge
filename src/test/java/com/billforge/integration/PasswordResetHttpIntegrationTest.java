package com.billforge.integration;

import com.billforge.app.BillforgeApplication;
import com.billforge.auth.entity.User;
import com.billforge.auth.repository.UserRepository;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.support.AsyncTestHelper;
import com.billforge.support.TestDataBuilder;
import com.billforge.support.TestSchemaHelper;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.repository.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP-level password reset: single-use Redis token, password change and
 * replay rejection. Uses the real filter chain and service; no Stripe.
 */
@SpringBootTest(classes = BillforgeApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Password reset HTTP flow")
class PasswordResetHttpIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TestSchemaHelper testSchemaHelper;
    @Autowired private TestDataBuilder testDataBuilder;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private AsyncTestHelper asyncTestHelper;

    private String schema;
    private Tenant tenant;
    private User user;
    private String slug;

    @BeforeEach
    void setUp() {
        schema = testSchemaHelper.createFreshSchema();
        slug = "reset-" + UUID.randomUUID().toString().substring(0, 8);
        tenant = testDataBuilder.tenant().schemaName(schema).name("Reset HTTP").build();
        tenant.setSlug(slug);
        tenant = tenantRepository.save(tenant);
        TenantContext.clear();

        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);
        user = testDataBuilder.user()
                .email("reset-user@acme.test")
                .name("Reset User")
                .password("OldPassword123!")
                .build();
        TenantContext.clear();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        asyncTestHelper.awaitIdle();
        var keys = redisTemplate.keys("pwd_reset:" + slug + ":*");
        if (keys != null && !keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
        tenantRepository.delete(tenant);
        testSchemaHelper.dropSchema(schema);
    }

    @Test
    @DisplayName("forgot-password always returns 200 and does not disclose the email")
    void forgotPassword_alwaysReturnsOk() throws Exception {
        mockMvc.perform(post("/api/v1/auth/forgot-password")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"tenantSlug":"%s","email":"nobody@acme.test"}
                                """.formatted(slug)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("reset-password consumes the token and updates the password")
    void resetPassword_updatesCredential_andRejectsReplay() throws Exception {
        String rawToken = UUID.randomUUID().toString();
        String tokenHash = sha256(rawToken);
        redisTemplate.opsForValue().set(
                "pwd_reset:" + slug + ":" + tokenHash,
                String.valueOf(user.getId()),
                15, TimeUnit.MINUTES);

        String body = """
                {
                  "tenantSlug": "%s",
                  "token": "%s",
                  "newPassword": "NewPassword123!"
                }
                """.formatted(slug, rawToken);

        mockMvc.perform(post("/api/v1/auth/reset-password")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);
        try {
            User updated = userRepository.findById(user.getId()).orElseThrow();
            assertTrue(passwordEncoder.matches("NewPassword123!", updated.getPassword()));
        } finally {
            TenantContext.clear();
        }

        // The token was consumed with GETDEL: replay must be rejected.
        mockMvc.perform(post("/api/v1/auth/reset-password")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("an unknown reset token is rejected with 400")
    void unknownToken_isRejected() throws Exception {
        mockMvc.perform(post("/api/v1/auth/reset-password")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "tenantSlug": "%s",
                                  "token": "%s",
                                  "newPassword": "NewPassword123!"
                                }
                                """.formatted(slug, UUID.randomUUID())))
                .andExpect(status().isBadRequest());
    }

    private String sha256(String value) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(
                digest.digest(value.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)));
    }
}

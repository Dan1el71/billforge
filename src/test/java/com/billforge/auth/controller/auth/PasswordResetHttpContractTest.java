package com.billforge.auth.controller.auth;

import com.billforge.app.exception.GlobalExceptionHandler;
import com.billforge.app.security.ClientIpResolver;
import com.billforge.auth.service.AuthService;
import com.billforge.auth.service.LoginRateLimiter;
import com.billforge.auth.service.PasswordResetService;
import com.billforge.auth.service.SignupService;
import com.billforge.shared.util.CookieUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP validation and wiring for the password-reset endpoints. No Spring
 * context and no Docker: the service is mocked and the controller's request
 * contract (validation, IP/User-Agent propagation) is exercised through MockMvc.
 */
@DisplayName("Password reset HTTP contract")
class PasswordResetHttpContractTest {

    private static final String TOKEN = "123e4567-e89b-42d3-a456-426614174000";

    private PasswordResetService passwordResetService;
    private ClientIpResolver clientIpResolver;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        passwordResetService = mock(PasswordResetService.class);
        clientIpResolver = mock(ClientIpResolver.class);
        when(clientIpResolver.resolve(any())).thenReturn("203.0.113.10");

        AuthController controller = new AuthController(
                mock(AuthService.class),
                mock(SignupService.class),
                passwordResetService,
                mock(CookieUtils.class),
                mock(LoginRateLimiter.class),
                clientIpResolver);

        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mockMvc = MockMvcBuilders
                .standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .addPlaceholderValue("api.version", "v1")
                .build();
    }

    @Test
    @DisplayName("a valid reset request reaches the service with the resolved client data")
    void resetPassword_validRequest() throws Exception {
        mockMvc.perform(post("/api/v1/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("User-Agent", "JUnit")
                        .content("""
                                {
                                  "tenantSlug": "acme",
                                  "token": "%s",
                                  "newPassword": "NewPassword123!"
                                }
                                """.formatted(TOKEN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        verify(passwordResetService).resetPassword(
                eq("acme"), eq(TOKEN), eq("NewPassword123!"),
                eq("203.0.113.10"), eq("JUnit"));
    }

    @Test
    @DisplayName("a malformed reset token is rejected before Redis is touched")
    void resetPassword_malformedToken_isRejected() throws Exception {
        mockMvc.perform(post("/api/v1/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "tenantSlug": "acme",
                                  "token": "*",
                                  "newPassword": "NewPassword123!"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VAL_6001"));

        verify(passwordResetService, never()).resetPassword(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("forgot-password returns 200 without disclosing whether the email exists")
    void forgotPassword_alwaysReturnsOk() throws Exception {
        mockMvc.perform(post("/api/v1/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "tenantSlug": "acme",
                                  "email": "missing@acme.test"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }
}

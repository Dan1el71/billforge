package com.billforge.auth;

import com.billforge.auth.dto.auth.AuthResponse;
import com.billforge.auth.dto.auth.SignupRequest;
import com.billforge.auth.service.SignupService;
import com.billforge.auth.service.TenantAuthService;
import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.shared.util.CookieUtils;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.repository.TenantOnboardingRepository;
import com.billforge.tenant.service.PlanService;
import com.billforge.tenant.service.TenantFlywayMigrationService;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Regression tests for the tenant slug derived during signup.
 *
 * The original implementation cleaned the email local part and then sliced it
 * with the length of the uncleaned prefix, which crashed with
 * StringIndexOutOfBoundsException for ordinary addresses such as
 * john.doe@example.com.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("SignupService provisional slug")
class SignupServiceTest {

    @Mock
    private TenantService tenantService;

    @Mock
    private TenantOnboardingRepository onboardingRepository;

    @Mock
    private TenantFlywayMigrationService tenantFlywayMigrationService;

    @Mock
    private TenantAuthService tenantScopedAuthService;

    @Mock
    private OutboxEventPublisher outboxEventPublisher;

    @Mock
    private CookieUtils cookieUtils;

    @Mock
    private PlanService planService;

    private SignupService signupService;

    @BeforeEach
    void setUp() {
        signupService = new SignupService(
                tenantService,
                onboardingRepository,
                tenantFlywayMigrationService,
                tenantScopedAuthService,
                outboxEventPublisher,
                cookieUtils,
                planService);

        when(tenantService.saveTenant(any(Tenant.class))).thenAnswer(invocation -> {
            Tenant tenant = invocation.getArgument(0);
            tenant.setId(101L);
            return tenant;
        });
        when(tenantScopedAuthService.createOwnerUserForSignup(any(), any(), any()))
                .thenReturn(AuthResponse.builder().build());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("john.doe@example.com signs up and derives johndoe")
    void dottedEmailDerivesSlugFromCleanedLocalPart() {
        assertEquals("johndoe", signupAndCaptureSlug("john.doe@example.com"));
    }

    @Test
    @DisplayName("john+tag@example.com signs up and derives johntag")
    void plusAddressDerivesSlugFromCleanedLocalPart() {
        assertEquals("johntag", signupAndCaptureSlug("john+tag@example.com"));
    }

    @Test
    @DisplayName("a repeated local part gets a deterministic unique slug")
    void repeatedLocalPart_getsSuffixedSlug() {
        when(tenantService.tenantSlugExists("johndoe")).thenReturn(true);

        assertEquals("johndoe-1", signupAndCaptureSlug("john.doe@another.example"));
    }

    @Test
    @DisplayName("an email with no alphanumeric characters falls back to a safe slug")
    void emptyCleanedLocalPartUsesFallbackSlug() {
        String slug = assertDoesNotThrow(() -> signupAndCaptureSlug("+++@example.com"));

        assertNotNull(slug);
        assertTrue(slug.startsWith("tenant"), "fallback slug should start with 'tenant': " + slug);
        assertTrue(slug.matches("[a-z0-9]{1,20}"), "fallback slug must stay within the slug contract: " + slug);
    }

    private String signupAndCaptureSlug(String email) {
        SignupRequest request = SignupRequest.builder()
                .name("John Doe")
                .email(email)
                .password("Password123!")
                .build();

        assertDoesNotThrow(() -> signupService.signup(request, new MockHttpServletResponse()));

        ArgumentCaptor<Tenant> tenantCaptor = ArgumentCaptor.forClass(Tenant.class);
        verify(tenantService).saveTenant(tenantCaptor.capture());

        Tenant tenant = tenantCaptor.getValue();
        assertNotNull(tenant.getSchemaName(), "signup must provision a schema name");
        verify(tenantFlywayMigrationService).createSchemaAndMigrate(tenant.getSchemaName());
        return tenant.getSlug();
    }
}

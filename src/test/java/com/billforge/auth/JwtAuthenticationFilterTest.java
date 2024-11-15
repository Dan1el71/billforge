package com.billforge.auth;

import com.billforge.auth.security.JwtAuthenticationFilter;
import com.billforge.auth.security.JwtTokenProvider;
import com.billforge.auth.service.PermissionCacheService;
import com.billforge.auth.service.SchemaCacheService;
import com.billforge.auth.service.TokenVersionCacheService;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.shared.util.CookieUtils;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the request-scoped cleanup contract of the JWT filter.
 *
 * These tests would fail if the filter stopped clearing TenantContext or the
 * SecurityContext on the happy path, on the super-admin path, on a rejected
 * token, or at the start of a request that reuses a pooled thread.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("JwtAuthenticationFilter request isolation")
class JwtAuthenticationFilterTest {

    @Mock
    private JwtTokenProvider jwtTokenProvider;

    @Mock
    private CookieUtils cookieUtils;

    @Mock
    private SchemaCacheService schemaCacheService;

    @Mock
    private TokenVersionCacheService tokenVersionCacheService;

    @Mock
    private PermissionCacheService permissionCacheService;

    private JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthenticationFilter(
                jwtTokenProvider, cookieUtils, schemaCacheService,
                tokenVersionCacheService, permissionCacheService);
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletRequest request(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.addHeader("Authorization", "Bearer jwt-token");
        return request;
    }

    @Test
    @DisplayName("tenant request sets context during the chain and clears it afterwards")
    void tenantRequest_contextClearedAfterChain() throws Exception {
        Claims claims = mock(Claims.class);
        when(claims.get("isSuperAdmin", Boolean.class)).thenReturn(false);
        when(jwtTokenProvider.validateToken("jwt-token")).thenReturn(true);
        when(jwtTokenProvider.getClaimFromToken(eq("jwt-token"), any())).thenReturn(claims);
        when(jwtTokenProvider.getUserIdFromToken("jwt-token")).thenReturn(7L);
        when(jwtTokenProvider.getTenantIdFromToken("jwt-token")).thenReturn(42L);
        when(jwtTokenProvider.getRoleIdFromToken("jwt-token")).thenReturn(3L);
        when(jwtTokenProvider.getTokenVersionFromToken("jwt-token")).thenReturn(1L);
        when(schemaCacheService.resolveSchemaName(42L)).thenReturn("tenant_42");
        when(tokenVersionCacheService.isTokenVersionValid("tenant_42", 7L, 1L)).thenReturn(true);
        when(permissionCacheService.getPermissions("tenant_42", 7L, 3L))
                .thenReturn(Set.of("BILLING_READ"));

        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            assertEquals(42L, TenantContext.getTenantId());
            assertEquals("tenant_42", TenantContext.getSchemaName());
            assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        };

        filter.doFilter(request("/api/v1/invoices"), response, chain);

        assertNull(TenantContext.getTenantId(), "tenantId leaked after a successful request");
        assertNull(TenantContext.getSchemaName(), "schema leaked after a successful request");
        assertNull(SecurityContextHolder.getContext().getAuthentication(),
                "authentication leaked after a successful request");
    }

    @Test
    @DisplayName("super admin request does not inherit or leak tenant context")
    void superAdminRequest_contextCleared() throws Exception {
        TenantContext.setTenantId(999L);
        TenantContext.setCurrentSchema("stale_schema");

        Claims claims = mock(Claims.class);
        when(claims.get("isSuperAdmin", Boolean.class)).thenReturn(true);
        when(claims.get("mustChangePassword", Boolean.class)).thenReturn(false);
        when(claims.getSubject()).thenReturn("1");
        when(claims.get("email", String.class)).thenReturn("admin@example.test");
        when(jwtTokenProvider.validateToken("jwt-token")).thenReturn(true);
        when(jwtTokenProvider.getClaimFromToken(eq("jwt-token"), any())).thenReturn(claims);

        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            assertNull(TenantContext.getTenantId(),
                    "super admin must never inherit a tenant from a pooled thread");
            assertNull(TenantContext.getSchemaName());
            assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        };

        filter.doFilter(request("/api/v1/admin/tenants"), response, chain);

        assertNull(TenantContext.getTenantId());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    @DisplayName("request without token clears context left by a previous request")
    void requestWithoutToken_clearsStaleContext() throws Exception {
        TenantContext.setTenantId(999L);
        TenantContext.setCurrentSchema("stale_schema");
        when(cookieUtils.extractAccessToken(any())).thenReturn(Optional.empty());

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/plans");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            assertFalse(TenantContext.hasTenant(), "stale tenant visible inside the filter chain");
            assertNull(SecurityContextHolder.getContext().getAuthentication());
        };

        filter.doFilter(request, response, chain);

        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("revoked token returns 401 and clears context")
    void revokedToken_returnsUnauthorizedAndClearsContext() throws Exception {
        Claims claims = mock(Claims.class);
        when(claims.get("isSuperAdmin", Boolean.class)).thenReturn(false);
        when(jwtTokenProvider.validateToken("jwt-token")).thenReturn(true);
        when(jwtTokenProvider.getClaimFromToken(eq("jwt-token"), any())).thenReturn(claims);
        when(jwtTokenProvider.getUserIdFromToken("jwt-token")).thenReturn(7L);
        when(jwtTokenProvider.getTenantIdFromToken("jwt-token")).thenReturn(42L);
        when(jwtTokenProvider.getRoleIdFromToken("jwt-token")).thenReturn(3L);
        when(jwtTokenProvider.getTokenVersionFromToken("jwt-token")).thenReturn(1L);
        when(schemaCacheService.resolveSchemaName(42L)).thenReturn("tenant_42");
        when(tokenVersionCacheService.isTokenVersionValid("tenant_42", 7L, 1L)).thenReturn(false);

        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            throw new AssertionError("chain must not run for a revoked token");
        };

        filter.doFilter(request("/api/v1/invoices"), response, chain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("TOKEN_REVOKED"));
        assertNull(TenantContext.getTenantId());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}

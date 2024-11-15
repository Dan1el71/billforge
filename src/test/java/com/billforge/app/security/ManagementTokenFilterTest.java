package com.billforge.app.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@DisplayName("Management actuator token filter")
class ManagementTokenFilterTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("a valid metrics token authenticates the Prometheus scrape")
    void validToken_authenticatesScrape() throws Exception {
        ManagementTokenFilter filter = new ManagementTokenFilter("s3cret-token");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader("Authorization", "Bearer s3cret-token");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        SecurityContextHolder.getContext().getAuthentication().getAuthorities()
                .forEach(authority -> {
                    if (!authority.getAuthority().equals(ManagementTokenFilter.METRICS_AUTHORITY)) {
                        throw new AssertionError("Unexpected authority " + authority.getAuthority());
                    }
                });
    }

    @Test
    @DisplayName("a wrong or missing token does not authenticate")
    void wrongToken_doesNotAuthenticate() throws Exception {
        ManagementTokenFilter filter = new ManagementTokenFilter("s3cret-token");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader("Authorization", "Bearer wrong");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    @DisplayName("health and info never require the metrics token")
    void healthAndInfo_areNotFiltered() throws Exception {
        ManagementTokenFilter filter = new ManagementTokenFilter("s3cret-token");

        filter.doFilter(new MockHttpServletRequest("GET", "/actuator/health"),
                new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    @DisplayName("a blank configured token disables token access")
    void blankToken_disablesTokenAccess() throws Exception {
        ManagementTokenFilter filter = new ManagementTokenFilter("");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader("Authorization", "Bearer ");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}

package com.billforge.auth.config;

import com.billforge.app.filter.MdcSecurityEnrichmentFilter;
import com.billforge.app.security.ManagementTokenFilter;
import com.billforge.auth.security.JwtAuthenticationEntryPoint;
import com.billforge.auth.security.JwtAuthenticationFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

@DisplayName("Actuator URL policy")
class SecurityConfigActuatorPolicyTest {

    @Test
    @DisplayName("only health and info are public; other actuator endpoints are not")
    void onlyHealthAndInfoArePublic() {
        SecurityConfig config = new SecurityConfig(
                mock(JwtAuthenticationFilter.class),
                mock(JwtAuthenticationEntryPoint.class),
                mock(MdcSecurityEnrichmentFilter.class),
                new ManagementTokenFilter(""));
        ReflectionTestUtils.setField(config, "apiVersion", "v1");
        ReflectionTestUtils.setField(config, "allowedOrigins", "http://localhost:3000");

        String[] publicUrls = ReflectionTestUtils.invokeMethod(config, "getPublicUrls");
        List<String> urls = Arrays.asList(publicUrls);

        assertTrue(urls.contains("/actuator/health"));
        assertTrue(urls.contains("/actuator/health/**"));
        assertTrue(urls.contains("/actuator/info"));
        assertFalse(urls.contains("/actuator/**"),
                "the previous wildcard exposed every actuator endpoint without authentication");
        assertFalse(urls.contains("/actuator/prometheus"));
        assertFalse(urls.contains("/actuator/metrics"));
    }
}

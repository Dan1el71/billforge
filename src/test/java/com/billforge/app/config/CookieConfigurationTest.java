package com.billforge.app.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.PropertyPlaceholderHelper;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the cookie security default per profile without starting a context.
 *
 * Production must always emit Secure auth cookies. Only the local dev and test
 * profiles may disable the flag for plain-HTTP localhost.
 */
@DisplayName("Cookie security configuration")
class CookieConfigurationTest {

    private static final PropertyPlaceholderHelper PLACEHOLDERS =
            new PropertyPlaceholderHelper("${", "}", ":", true);

    @Test
    @DisplayName("the base configuration is Secure by default")
    void baseConfigurationIsSecureByDefault() throws IOException {
        assertTrue(resolvedBoolean("application.yaml", "app.cookie.secure"));
    }

    @Test
    @DisplayName("the production profile never disables Secure cookies")
    void productionProfileUsesSecureCookies() throws IOException {
        assertTrue(resolvedBoolean("application-prod.yaml", "app.cookie.secure"));
    }

    @Test
    @DisplayName("the development profile opts out explicitly for local HTTP")
    void developmentProfileAllowsInsecureCookies() throws IOException {
        assertFalse(resolvedBoolean("application-dev.yaml", "app.cookie.secure"));
    }

    @Test
    @DisplayName("the test profile opts out explicitly for MockMvc over HTTP")
    void testProfileAllowsInsecureCookies() throws IOException {
        assertFalse(resolvedBoolean("application-test.yaml", "app.cookie.secure"));
    }

    private boolean resolvedBoolean(String resource, String key) throws IOException {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load(resource, new ClassPathResource(resource));
        PropertySource<?> source = sources.get(0);
        String raw = String.valueOf(source.getProperty(key));
        String resolved = PLACEHOLDERS.replacePlaceholders(raw, name -> null);
        return Boolean.parseBoolean(resolved);
    }
}

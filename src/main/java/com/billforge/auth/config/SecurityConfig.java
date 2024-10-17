package com.billforge.auth.config;

import com.billforge.app.filter.MdcSecurityEnrichmentFilter;
import com.billforge.app.security.ManagementTokenFilter;
import com.billforge.auth.security.JwtAuthenticationEntryPoint;
import com.billforge.auth.security.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    @Value("${api.version}")
    private String apiVersion;

    @Value("${cors.allowed-origins}")
    private String allowedOrigins;

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint;
    private final MdcSecurityEnrichmentFilter mdcSecurityEnrichmentFilter;
    private final ManagementTokenFilter managementTokenFilter;

    private String[] getPublicUrls() {
        return new String[]{
                // CSRF bootstrap - the SPA reads the XSRF-TOKEN cookie from this call
                "/api/" + apiVersion + "/auth/csrf",

                // Auth - only these specific endpoints are public
                "/api/" + apiVersion + "/auth/login",
                "/api/" + apiVersion + "/auth/signup",
                "/api/" + apiVersion + "/auth/refresh",
                "/api/" + apiVersion + "/auth/forgot-password",
                "/api/" + apiVersion + "/auth/reset-password",

                // Admin auth - login/refresh only, logout is authenticated
                "/api/" + apiVersion + "/admin/auth/login",
                "/api/" + apiVersion + "/admin/auth/refresh",

                // Platform public endpoints
                "/api/" + apiVersion + "/plans",
                "/api/" + apiVersion + "/plans/{id}",
                "/api/" + apiVersion + "/health",

                // Payment webhooks - authenticated via Stripe signature, not JWT
                "/api/" + apiVersion + "/webhooks/**",

                // API docs
                "/swagger-ui/**",
                "/swagger-ui.html",
                "/api-docs/**",
                "/v3/api-docs/**",

                // Actuator: only liveness/info are public. Metrics and the
                // Prometheus scrape endpoint require SUPER_ADMIN or the
                // MANAGEMENT_METRICS_TOKEN bearer token (see ManagementTokenFilter).
                "/actuator/health",
                "/actuator/health/**",
                "/actuator/info"
        };
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        CookieCsrfTokenRepository csrfTokenRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfTokenRepository.setCookiePath("/");

        http
                // CSRF protection is required because authentication travels in cookies.
                // The SPA obtains the token from GET /api/v1/auth/csrf and echoes the
                // XSRF-TOKEN cookie in the X-XSRF-TOKEN header on every mutation.
                // Stripe webhooks are exempt: they are authenticated by their HMAC
                // signature and cannot carry a browser CSRF token.
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers("/api/" + apiVersion + "/webhooks/**"))

                .cors(cors -> cors.configurationSource(corsConfigurationSource()))

                .exceptionHandling(ex ->
                        ex.authenticationEntryPoint(jwtAuthenticationEntryPoint))

                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                .headers(headers -> headers
                        .frameOptions(frame -> frame.deny())
                        .contentTypeOptions(contentType -> {})
                        .httpStrictTransportSecurity(hsts -> hsts
                                .includeSubDomains(true)
                                .maxAgeInSeconds(31536000))
                        .referrerPolicy(referrer -> referrer
                                .policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .addHeaderWriter(new StaticHeadersWriter(
                                "Permissions-Policy", "camera=(), microphone=(), geolocation=()"))
                        .contentSecurityPolicy(csp -> csp
                                .policyDirectives("default-src 'self'; " +
                                        "script-src 'self' 'unsafe-inline'; " +
                                        "style-src 'self' 'unsafe-inline'; " +
                                        "img-src 'self' data:; " +
                                        "font-src 'self' data:; " +
                                        "connect-src 'self'; " +
                                        "frame-ancestors 'none'; " +
                                        "object-src 'none'; " +
                                        "base-uri 'self'")))

                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(getPublicUrls()).permitAll()
                        .requestMatchers("/actuator/**").hasAuthority("SUPER_ADMIN")
                        .requestMatchers("/api/" + apiVersion + "/admin/**")
                        .hasAuthority("SUPER_ADMIN")
                        .anyRequest().authenticated()
                )

                // JWT filter runs first, then MDC enrichment picks up the auth context
                .addFilterBefore(jwtAuthenticationFilter,
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(mdcSecurityEnrichmentFilter,
                        JwtAuthenticationFilter.class)
                // Runs after the JWT filter on purpose: that filter clears the
                // SecurityContext at the start of every request.
                .addFilterAfter(managementTokenFilter,
                        MdcSecurityEnrichmentFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(
            AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();

        List<String> origins = Arrays.asList(allowedOrigins.split(","));
        origins.replaceAll(String::trim);
        config.setAllowedOrigins(origins);

        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setExposedHeaders(List.of("Set-Cookie", "X-XSRF-TOKEN"));

        // Required for cookies (access_token, refresh_token, XSRF-TOKEN) on cross-origin requests
        config.setAllowCredentials(true);

        // Cache preflight for 1 hour
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }
}

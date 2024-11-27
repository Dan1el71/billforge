package com.billforge.app.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Authenticates Prometheus scrapes against the management endpoints.
 *
 * <p>Only {@code /actuator/health} and {@code /actuator/info} are public. The
 * other actuator endpoints (notably {@code /actuator/prometheus}) require
 * either a SUPER_ADMIN JWT or the bearer token configured in
 * {@code MANAGEMENT_METRICS_TOKEN}. If the token is blank, token access is
 * disabled and only JWT super-admins can read the metrics.</p>
 *
 * <p>This filter runs after {@link com.billforge.auth.security.JwtAuthenticationFilter}
 * because that filter clears the security context at the start of a request.</p>
 */
@Component
@Slf4j
public class ManagementTokenFilter extends OncePerRequestFilter {

    static final String METRICS_AUTHORITY = "SUPER_ADMIN";
    private static final String BEARER = "Bearer ";

    private final byte[] expectedToken;

    public ManagementTokenFilter(@Value("${app.management.metrics-token:}") String metricsToken) {
        this.expectedToken = metricsToken == null
                ? new byte[0]
                : metricsToken.trim().getBytes(StandardCharsets.UTF_8);
        if (this.expectedToken.length == 0) {
            log.info("MANAGEMENT_METRICS_TOKEN is not configured; "
                    + "actuator metrics require a SUPER_ADMIN JWT");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (!path.startsWith("/actuator/")) {
            return true;
        }
        return path.equals("/actuator/health")
                || path.startsWith("/actuator/health/")
                || path.equals("/actuator/info");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (expectedToken.length > 0) {
            String header = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (header != null && header.startsWith(BEARER)) {
                byte[] presented = header.substring(BEARER.length()).trim()
                        .getBytes(StandardCharsets.UTF_8);
                if (MessageDigest.isEqual(expectedToken, presented)) {
                    UsernamePasswordAuthenticationToken authentication =
                            new UsernamePasswordAuthenticationToken(
                                    "metrics-scraper", null,
                                    List.of(new SimpleGrantedAuthority(METRICS_AUTHORITY)));
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                }
            }
        }

        filterChain.doFilter(request, response);
    }
}

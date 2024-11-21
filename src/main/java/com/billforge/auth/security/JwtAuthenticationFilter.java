package com.billforge.auth.security;

import com.billforge.auth.service.PermissionCacheService;
import com.billforge.auth.service.SchemaCacheService;
import com.billforge.auth.service.TokenVersionCacheService;
import com.billforge.shared.constant.SecurityConstants;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.shared.util.CookieUtils;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.jsonwebtoken.Claims;

@Component
@RequiredArgsConstructor
@Slf4j
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider jwtTokenProvider;
    private final CookieUtils cookieUtils;
    private final SchemaCacheService schemaCacheService;
    private final TokenVersionCacheService tokenVersionCacheService;
    private final PermissionCacheService permissionCacheService;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        log.debug("JWT filter executing for: {}", request.getRequestURI());

        // A pooled request thread can be reused. Never trust context left over by a
        // previous request, even when this request carries no token at all.
        TenantContext.clear();
        SecurityContextHolder.clearContext();

        String jwt = getJwtFromRequest(request);

        if (!StringUtils.hasText(jwt) || !jwtTokenProvider.validateToken(jwt)) {
            filterChain.doFilter(request, response);
            return;
        }

        Long userId = null;
        try {
            Claims claims = jwtTokenProvider.getClaimFromToken(jwt, Function.identity());
            Boolean isSuperAdmin = claims.get("isSuperAdmin", Boolean.class);

            if (Boolean.TRUE.equals(isSuperAdmin)) {
                userId = Long.parseLong(claims.getSubject());
                boolean mustChangePassword = Boolean.TRUE.equals(
                        claims.get("mustChangePassword", Boolean.class));

                UserPrincipal principal = new UserPrincipal(
                        userId,
                        claims.get("email", String.class),
                        null, null, null, null, null,
                        List.of(SecurityConstants.SUPER_ADMIN_ROLE),
                        mustChangePassword);

                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(
                                principal, null, principal.getAuthorities());
                authentication.setDetails(
                        new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);

                if (mustChangePassword && !isPasswordChangeAllowed(request)) {
                    log.warn("Super admin must change password before accessing {}", request.getRequestURI());
                    sendForbidden(response, "AUTH_PASSWORD_CHANGE_REQUIRED",
                            "Password change required before using the platform");
                    return;
                }

                filterChain.doFilter(request, response);
                return;
            }

            userId = jwtTokenProvider.getUserIdFromToken(jwt);
            Long tenantId = jwtTokenProvider.getTenantIdFromToken(jwt);
            Long roleId = jwtTokenProvider.getRoleIdFromToken(jwt);
            Long tokenVersion = jwtTokenProvider.getTokenVersionFromToken(jwt);

            String schemaName = schemaCacheService.resolveSchemaName(tenantId);

            TenantContext.setTenantId(tenantId);
            TenantContext.setCurrentSchema(schemaName);
            log.debug("TenantContext set: tenantId={} schema={}", tenantId, schemaName);

            if (!tokenVersionCacheService.isTokenVersionValid(schemaName, userId, tokenVersion)) {
                log.warn("Rejected revoked token: userId={} claimedVersion={}", userId, tokenVersion);
                sendUnauthorized(response, "TOKEN_REVOKED", "Token has been revoked");
                return;
            }

            Set<String> permissions = permissionCacheService.getPermissions(schemaName, userId, roleId);

            List<GrantedAuthority> authorities = permissions.stream()
                    .map(p -> new SimpleGrantedAuthority("PERMISSION_" + p))
                    .collect(Collectors.toList());

            UserPrincipal principal = new UserPrincipal(
                    userId, null, null, tenantId, schemaName, roleId, null,
                    new java.util.ArrayList<>(permissions));

            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(
                            principal, null, authorities);
            authentication.setDetails(
                    new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);

            filterChain.doFilter(request, response);

        } catch (Exception e) {
            log.error("Auth filter failure userId={}: {}", userId, e.getMessage(), e);
            sendUnauthorized(response, "UNAUTHORIZED", "Authorization service unavailable");
        } finally {
            // The request-scoped ThreadLocals must never outlive this request. This
            // covers the happy path, the super-admin path, early returns and errors.
            SecurityContextHolder.clearContext();
            TenantContext.clear();
        }
    }

    private boolean isPasswordChangeAllowed(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri.endsWith("/admin/auth/change-password")
                || uri.endsWith("/admin/auth/logout");
    }

    private String getJwtFromRequest(HttpServletRequest request) {
        Optional<String> cookieToken = cookieUtils.extractAccessToken(request);
        if (cookieToken.isPresent()) {
            return cookieToken.get();
        }

        String bearerToken = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith(SecurityConstants.BEARER_PREFIX)) {
            return bearerToken.substring(7);
        }
        return null;
    }

    private void sendUnauthorized(HttpServletResponse response, String code, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(String.format(
                "{\"success\":false,\"error\":{\"code\":\"%s\",\"message\":\"%s\"}}",
                code, message));
    }

    private void sendForbidden(HttpServletResponse response, String code, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(String.format(
                "{\"success\":false,\"error\":{\"code\":\"%s\",\"message\":\"%s\"}}",
                code, message));
    }
}

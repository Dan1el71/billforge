package com.billforge.auth;

import com.billforge.auth.dto.user.ChangeUserRoleRequest;
import com.billforge.auth.dto.user.ChangeUserStatusRequest;
import com.billforge.auth.dto.user.UpdateOwnProfileRequest;
import com.billforge.auth.dto.user.UserResponse;
import com.billforge.auth.entity.Role;
import com.billforge.auth.entity.User;
import com.billforge.auth.mapper.UserMapper;
import com.billforge.auth.repository.UserRepository;
import com.billforge.auth.security.UserPrincipal;
import com.billforge.auth.service.PermissionCacheService;
import com.billforge.auth.service.RefreshTokenService;
import com.billforge.auth.service.TokenVersionCacheService;
import com.billforge.auth.service.UserScopedService;
import com.billforge.auth.service.UserService;
import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.shared.enums.auth.Status;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.tenant.service.PlanLimitService;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Role, status and credential changes must revoke access tokens. The service
 * bumps the user's tokenVersion; JwtAuthenticationFilter rejects any token
 * whose version no longer matches.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("UserService access-token revocation")
class UserServiceTokenRevocationTest {

    private static final Long USER_ID = 42L;
    private static final String SCHEMA = "schema_acme_1795627312011";

    @Mock private UserRepository userRepository;
    @Mock private UserScopedService userScopedService;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private TenantService tenantService;
    @Mock private OutboxEventPublisher outboxEventPublisher;
    @Mock private PlanLimitService planLimitService;
    @Mock private UserMapper userMapper;
    @Mock private PermissionCacheService permissionCacheService;
    @Mock private TokenVersionCacheService tokenVersionCacheService;
    @Mock private RefreshTokenService refreshTokenService;

    private UserService userService;
    private User user;

    @BeforeEach
    void setUp() {
        userService = new UserService(userRepository, userScopedService, passwordEncoder,
                tenantService, outboxEventPublisher, planLimitService, userMapper,
                permissionCacheService, tokenVersionCacheService, refreshTokenService);
        user = User.builder()
                .name("Ada")
                .email("ada@acme.test")
                .password("hash")
                .status(Status.ACTIVE)
                .tokenVersion(1L)
                .role(Role.builder().name("ADMIN").build())
                .build();
        TenantContext.setTenantId(7L);
        TenantContext.setCurrentSchema(SCHEMA);
        lenient().when(tenantService.fetchTenantName()).thenReturn("Acme");
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("role change increments tokenVersion and evicts permissions")
    void roleChange_revokesTokens() {
        when(userScopedService.changeRole(eq(USER_ID), any(ChangeUserRoleRequest.class))).thenReturn(user);

        userService.changeUserRole(USER_ID, request("ADMIN"));

        verify(tokenVersionCacheService).incrementTokenVersion(SCHEMA, USER_ID);
        verify(permissionCacheService).evictUser(SCHEMA, USER_ID);
    }

    @Test
    @DisplayName("status change increments tokenVersion")
    void statusChange_revokesTokens() {
        when(userScopedService.changeStatus(USER_ID, Status.SUSPENDED, null)).thenReturn(user);

        userService.changeUserStatus(USER_ID, ChangeUserStatusRequest.builder()
                .status(Status.SUSPENDED)
                .build());

        verify(tokenVersionCacheService).incrementTokenVersion(SCHEMA, USER_ID);
    }

    @Test
    @DisplayName("own password change increments tokenVersion")
    void ownPasswordChange_revokesTokens() {
        authenticate(USER_ID);
        UpdateOwnProfileRequest request = UpdateOwnProfileRequest.builder()
                .currentPassword("old")
                .newPassword("NewPassword123!")
                .build();
        when(userScopedService.updateProfile(USER_ID, request, passwordEncoder)).thenReturn(user);
        when(userMapper.toResponseWithRole(user)).thenReturn(UserResponse.builder().id(USER_ID).build());

        userService.updateMyProfile(request);

        verify(tokenVersionCacheService).incrementTokenVersion(SCHEMA, USER_ID);
        verify(refreshTokenService).revokeAllUserTokens(user);
    }

    @Test
    @DisplayName("name-only profile update does not revoke tokens")
    void nameOnlyProfileUpdate_keepsTokens() {
        authenticate(USER_ID);
        UpdateOwnProfileRequest request = UpdateOwnProfileRequest.builder()
                .name("Ada Lovelace")
                .build();
        when(userScopedService.updateProfile(USER_ID, request, passwordEncoder)).thenReturn(user);
        when(userMapper.toResponseWithRole(user)).thenReturn(UserResponse.builder().id(USER_ID).build());

        userService.updateMyProfile(request);

        verify(tokenVersionCacheService, never()).incrementTokenVersion(anyString(), any());
        verify(refreshTokenService, never()).revokeAllUserTokens(any());
        verify(outboxEventPublisher).save(any(), anyString(), any());
    }

    private ChangeUserRoleRequest request(String role) {
        return ChangeUserRoleRequest.builder().roleName(role).build();
    }

    private void authenticate(Long userId) {
        UserPrincipal principal = new UserPrincipal(
                userId, "ada@acme.test", "hash", 7L, SCHEMA, 2L, "OWNER", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }
}

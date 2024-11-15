package com.billforge.integration;

import com.billforge.app.BillforgeApplication;
import com.billforge.auth.dto.user.ChangeUserRoleRequest;
import com.billforge.auth.dto.user.ChangeUserStatusRequest;
import com.billforge.auth.dto.user.UpdateOwnProfileRequest;
import com.billforge.auth.entity.User;
import com.billforge.auth.repository.UserRepository;
import com.billforge.auth.security.JwtTokenProvider;
import com.billforge.auth.security.UserPrincipal;
import com.billforge.auth.service.UserService;
import com.billforge.shared.enums.auth.Status;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.support.TestDataBuilder;
import com.billforge.support.TestSchemaHelper;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.repository.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Proves that a role change, a status change and an own password change make
 * already-issued access tokens unusable at the HTTP layer.
 */
@SpringBootTest(classes = BillforgeApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Access token revocation")
class AccessRevocationIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private UserService userService;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private TestSchemaHelper testSchemaHelper;
    @Autowired private TestDataBuilder testDataBuilder;

    private String schema;
    private Tenant tenant;
    private User user;

    @BeforeEach
    void setUp() {
        schema = testSchemaHelper.createFreshSchema();
        tenant = testDataBuilder.tenant().schemaName(schema).name("Revocation Tenant").build();
        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);
        user = testDataBuilder.user().email("revoked@acme.test").name("Revoked User").build();
        user.setPassword(passwordEncoder.encode("OldPassword123!"));
        user = userRepository.save(user);
        TenantContext.clear();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
        tenantRepository.delete(tenant);
        testSchemaHelper.dropSchema(schema);
    }

    @Test
    @DisplayName("role change invalidates the old access token")
    void roleChange_revokesOldAccessToken() throws Exception {
        String oldToken = tokenFor(user);

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken))
                .andExpect(status().isOk());

        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);
        try {
            userService.changeUserRole(user.getId(),
                    ChangeUserRoleRequest.builder().roleName("ADMIN").build());
        } finally {
            TenantContext.clear();
        }

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("status change invalidates the old access token")
    void statusChange_revokesOldAccessToken() throws Exception {
        String oldToken = tokenFor(user);

        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);
        try {
            userService.changeUserStatus(user.getId(),
                    ChangeUserStatusRequest.builder().status(Status.SUSPENDED).build());
        } finally {
            TenantContext.clear();
        }

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("own password change invalidates the old access token")
    void ownPasswordChange_revokesOldAccessToken() throws Exception {
        String oldToken = tokenFor(user);

        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);
        UserPrincipal principal = new UserPrincipal(
                user.getId(), user.getEmail(), null, tenant.getId(), schema,
                user.getRole().getId(), "OWNER", List.of());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        try {
            userService.updateMyProfile(UpdateOwnProfileRequest.builder()
                    .currentPassword("OldPassword123!")
                    .newPassword("NewPassword123!")
                    .build());
        } finally {
            TenantContext.clear();
            SecurityContextHolder.clearContext();
        }

        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken))
                .andExpect(status().isUnauthorized());
    }

    private String tokenFor(User user) {
        return jwtTokenProvider.generateToken(
                user.getId(), tenant.getId(), user.getRole().getId(), user.getTokenVersion());
    }
}

package com.billforge.integration;

import com.billforge.app.BillforgeApplication;
import com.billforge.auth.entity.Role;
import com.billforge.auth.entity.User;
import com.billforge.auth.repository.RoleRepository;
import com.billforge.auth.security.JwtTokenProvider;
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
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP-level RBAC and tenant-isolation checks.
 *
 * <p>Two real tenant schemas are created. A token for tenant A must only see
 * tenant A users, a token for tenant B cannot read an id that exists only in
 * tenant A, and an EMPLOYEE role cannot manage users. The JWT filter,
 * permission cache and method security all run for real.</p>
 */
@SpringBootTest(classes = BillforgeApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("RBAC and cross-tenant HTTP access")
class RbacCrossTenantIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private RoleRepository roleRepository;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private TestSchemaHelper testSchemaHelper;
    @Autowired private TestDataBuilder testDataBuilder;

    private String schemaA;
    private String schemaB;
    private Tenant tenantA;
    private Tenant tenantB;
    private User ownerA;
    private User secondUserA;
    private User ownerB;
    private User employeeA;

    @BeforeEach
    void setUp() {
        schemaA = testSchemaHelper.createFreshSchema();
        tenantA = testDataBuilder.tenant().schemaName(schemaA).name("Tenant A").build();
        TenantContext.clear();

        schemaB = testSchemaHelper.createFreshSchema();
        tenantB = testDataBuilder.tenant().schemaName(schemaB).name("Tenant B").build();
        TenantContext.clear();

        TenantContext.setTenantId(tenantA.getId());
        TenantContext.setCurrentSchema(schemaA);
        ownerA = testDataBuilder.user().email("owner-a@acme.test").name("Owner A").build();
        secondUserA = testDataBuilder.user().email("second-a@acme.test").name("Second A").build();
        Role employeeRole = roleRepository.findByName("EMPLOYEE").orElseThrow();
        employeeA = testDataBuilder.user()
                .email("employee-a@acme.test")
                .name("Employee A")
                .role(employeeRole)
                .build();
        TenantContext.clear();

        TenantContext.setTenantId(tenantB.getId());
        TenantContext.setCurrentSchema(schemaB);
        ownerB = testDataBuilder.user().email("owner-b@globex.test").name("Owner B").build();
        TenantContext.clear();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        tenantRepository.delete(tenantA);
        tenantRepository.delete(tenantB);
        testSchemaHelper.dropSchema(schemaA);
        testSchemaHelper.dropSchema(schemaB);
    }

    @Test
    @DisplayName("tenant A token only lists tenant A users")
    void tenantAToken_listsOnlyTenantAUsers() throws Exception {
        String response = mockMvc.perform(get("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerA, tenantA)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        org.junit.jupiter.api.Assertions.assertTrue(response.contains("owner-a@acme.test"));
        org.junit.jupiter.api.Assertions.assertTrue(response.contains("second-a@acme.test"));
        org.junit.jupiter.api.Assertions.assertFalse(response.contains("owner-b@globex.test"),
                "tenant B users must never appear in tenant A's listing");
    }

    @Test
    @DisplayName("tenant B token cannot read tenant A's second user id")
    void tenantBToken_cannotReadTenantAUser() throws Exception {
        mockMvc.perform(get("/api/v1/users/{id}", secondUserA.getId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerB, tenantB)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("EMPLOYEE can read but cannot manage users")
    void employeeRole_cannotManageUsers() throws Exception {
        mockMvc.perform(get("/api/v1/users")
                        .header(HttpHeaders.AUTHORIZATION, bearer(employeeA, tenantA)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/users")
                        .with(csrf())
                        .header(HttpHeaders.AUTHORIZATION, bearer(employeeA, tenantA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "name": "Intruder",
                                  "email": "intruder@acme.test",
                                  "password": "Password123!",
                                  "roleName": "EMPLOYEE"
                                }
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("request without a token is rejected")
    void noToken_isUnauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/users"))
                .andExpect(status().isUnauthorized());
    }

    private String bearer(User user, Tenant tenant) {
        return "Bearer " + jwtTokenProvider.generateToken(
                user.getId(),
                tenant.getId(),
                user.getRole().getId(),
                user.getTokenVersion());
    }
}

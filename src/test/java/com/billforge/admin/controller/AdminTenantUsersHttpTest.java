package com.billforge.admin.controller;

import com.billforge.admin.service.AdminTenantScopedService;
import com.billforge.admin.service.AdminTenantService;
import com.billforge.admin.service.AuditLogWriter;
import com.billforge.auth.dto.user.UserResponse;
import com.billforge.auth.service.PermissionCacheService;
import com.billforge.shared.enums.auth.Status;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.mapper.TenantMapper;
import com.billforge.tenant.service.PlanService;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP contract for GET /api/v1/admin/tenants/{id}/users.
 *
 * <p>The service is real and its dependencies are mocks: this catches the
 * regression where the controller path set only the tenant id and the scoped
 * repository fell back to the public schema.</p>
 */
@DisplayName("Admin tenant users HTTP contract")
class AdminTenantUsersHttpTest {

    private TenantService tenantService;
    private AdminTenantScopedService scopedService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        tenantService = mock(TenantService.class);
        scopedService = mock(AdminTenantScopedService.class);

        AdminTenantService adminTenantService = new AdminTenantService(
                tenantService,
                scopedService,
                mock(JdbcTemplate.class),
                mock(TenantMapper.class),
                mock(PermissionCacheService.class),
                mock(PlanService.class),
                mock(AuditLogWriter.class));

        mockMvc = MockMvcBuilders
                .standaloneSetup(new AdminTenantController(adminTenantService))
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .addPlaceholderValue("api.version", "v1")
                .build();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("GET /admin/tenants/{id}/users returns users from the tenant schema")
    void getTenantUsers_returnsPageFromTenantSchema() throws Exception {
        Tenant tenant = Tenant.builder()
                .name("Acme")
                .schemaName("schema_acme_1795627312011")
                .status(Status.ACTIVE)
                .build();
        tenant.setId(42L);
        when(tenantService.getTenantById(42L)).thenReturn(tenant);

        AtomicReference<String> schemaSeenByRepository = new AtomicReference<>();
        when(scopedService.getUsersInTenant(any(Pageable.class))).thenAnswer(invocation -> {
            schemaSeenByRepository.set(TenantContext.getSchemaName());
            assertEquals(42L, TenantContext.getTenantId());
            return new PageImpl<>(List.of(UserResponse.builder()
                    .id(7L)
                    .name("Owner")
                    .email("owner@acme.test")
                    .roleName("OWNER")
                    .status(Status.ACTIVE)
                    .build()));
        });

        mockMvc.perform(get("/api/v1/admin/tenants/42/users").param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.content[0].email").value("owner@acme.test"))
                .andExpect(jsonPath("$.data.content[0].roleName").value("OWNER"));

        assertEquals("schema_acme_1795627312011", schemaSeenByRepository.get());
    }
}

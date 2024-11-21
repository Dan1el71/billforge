package com.billforge.admin;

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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Admin tenant user listing")
class AdminTenantServiceTest {

    private TenantService tenantService;
    private AdminTenantScopedService scopedService;
    private AdminTenantService service;

    @BeforeEach
    void setUp() {
        tenantService = mock(TenantService.class);
        scopedService = mock(AdminTenantScopedService.class);
        service = new AdminTenantService(
                tenantService,
                scopedService,
                mock(JdbcTemplate.class),
                mock(TenantMapper.class),
                mock(PermissionCacheService.class),
                mock(PlanService.class),
                mock(AuditLogWriter.class));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("getTenantUsers sets both tenantId and schemaName before querying")
    void getTenantUsers_setsSchemaContext() {
        Tenant tenant = tenant();
        when(tenantService.getTenantById(42L)).thenReturn(tenant);

        AtomicReference<Long> seenTenantId = new AtomicReference<>();
        AtomicReference<String> seenSchema = new AtomicReference<>();
        Page<UserResponse> page = new PageImpl<>(List.of(UserResponse.builder()
                .id(1L).email("owner@acme.test").build()));
        when(scopedService.getUsersInTenant(any(Pageable.class))).thenAnswer(invocation -> {
            seenTenantId.set(TenantContext.getTenantId());
            seenSchema.set(TenantContext.getSchemaName());
            return page;
        });

        Page<UserResponse> result = service.getTenantUsers(42L, PageRequest.of(0, 20));

        assertEquals(1, result.getTotalElements());
        assertEquals(42L, seenTenantId.get());
        assertEquals("schema_acme_1795627312011", seenSchema.get());
        verify(scopedService).getUsersInTenant(any(Pageable.class));
    }

    @Test
    @DisplayName("the tenant context is cleared after a successful query")
    void getTenantUsers_clearsContext() {
        when(tenantService.getTenantById(42L)).thenReturn(tenant());
        when(scopedService.getUsersInTenant(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        service.getTenantUsers(42L, PageRequest.of(0, 20));

        assertNull(TenantContext.getTenantId());
        assertNull(TenantContext.getSchemaName());
    }

    @Test
    @DisplayName("the tenant context is cleared when the scoped query fails")
    void getTenantUsers_clearsContextOnFailure() {
        when(tenantService.getTenantById(42L)).thenReturn(tenant());
        when(scopedService.getUsersInTenant(any(Pageable.class)))
                .thenThrow(new IllegalStateException("boom"));

        assertThrows(IllegalStateException.class,
                () -> service.getTenantUsers(42L, PageRequest.of(0, 20)));

        assertNull(TenantContext.getTenantId());
        assertNull(TenantContext.getSchemaName());
    }

    @Test
    @DisplayName("an unsafe schema in the tenant row is rejected before context routing")
    void getTenantUsers_rejectsUnsafeSchema() {
        Tenant tenant = tenant();
        tenant.setSchemaName("bad\"; DROP SCHEMA public; --");
        when(tenantService.getTenantById(42L)).thenReturn(tenant);

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> service.getTenantUsers(42L, PageRequest.of(0, 20)));

        assertTrue(error.getMessage().contains("Invalid schema name"));
        assertNull(TenantContext.getTenantId());
    }

    private Tenant tenant() {
        Tenant tenant = Tenant.builder()
                .name("Acme")
                .schemaName("schema_acme_1795627312011")
                .status(Status.ACTIVE)
                .build();
        tenant.setId(42L);
        return tenant;
    }
}

package com.billforge.integration;

import com.billforge.app.BillforgeApplication;
import com.billforge.auth.entity.Role;
import com.billforge.auth.entity.User;
import com.billforge.auth.repository.RoleRepository;
import com.billforge.auth.security.JwtTokenProvider;
import com.billforge.billing.entity.Invoice;
import com.billforge.billing.entity.Subscription;
import com.billforge.billing.repository.InvoiceRepository;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.billing.service.SubscriptionService;
import com.billforge.shared.enums.billing.SubscriptionStatus;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.support.AsyncTestHelper;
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
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP-level upgrade flow: the endpoint creates an invoice/Stripe order for the
 * target plan but must not change the subscription until payment is verified.
 * Also covers method-security denial for an EMPLOYEE role.
 */
@SpringBootTest(classes = BillforgeApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(BillingFlowIntegrationTest.TestConfig.class)
@DisplayName("Upgrade HTTP flow")
class UpgradeHttpIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtTokenProvider jwtTokenProvider;
    @Autowired private RoleRepository roleRepository;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private TestSchemaHelper testSchemaHelper;
    @Autowired private TestDataBuilder testDataBuilder;
    @Autowired private SubscriptionService subscriptionService;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private AsyncTestHelper asyncTestHelper;

    private String schema;
    private Tenant tenant;
    private User owner;
    private User employee;

    @BeforeEach
    void setUp() {
        schema = testSchemaHelper.createFreshSchema();
        tenant = testDataBuilder.tenant().schemaName(schema).name("Upgrade HTTP").build();
        TenantContext.clear();

        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);
        owner = testDataBuilder.user().email("upgrade-owner@acme.test").name("Upgrade Owner").build();
        Role employeeRole = roleRepository.findByName("EMPLOYEE").orElseThrow();
        employee = testDataBuilder.user()
                .email("upgrade-employee@acme.test")
                .name("Upgrade Employee")
                .role(employeeRole)
                .build();
        subscriptionService.autoSubscribeToFreePlan();
        TenantContext.clear();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        asyncTestHelper.awaitIdle();
        tenantRepository.delete(tenant);
        testSchemaHelper.dropSchema(schema);
    }

    @Test
    @DisplayName("POST /upgrade/pro creates the target-plan invoice but does not change the plan")
    void upgradeToPro_createsInvoiceWithoutChangingPlan() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/subscriptions/upgrade/pro")
                        .with(csrf())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"billingCycle\":\"MONTHLY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentIntentId").isNotEmpty())
                .andExpect(jsonPath("$.data.targetPlanName").value("Pro"))
                .andExpect(jsonPath("$.data.billingCycle").value("MONTHLY"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertTrue(body.contains("\"invoiceId\""), "the response must expose the upgrade invoice id");

        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);
        try {
            Subscription subscription = subscriptionRepository.findFirstByStatusIn(
                            List.of(SubscriptionStatus.ACTIVE, SubscriptionStatus.TRIALING))
                    .orElseThrow();
            assertEquals(testDataBuilder.getFreePlan().getId(), subscription.getPlanId(),
                    "the plan must not change before payment is verified");
            assertNotNull(subscription.getUpgradePendingInvoiceId());
            assertEquals(testDataBuilder.getProPlan().getId(), subscription.getUpgradePendingPlanId());

            Invoice invoice = invoiceRepository.findById(subscription.getUpgradePendingInvoiceId())
                    .orElseThrow();
            assertEquals(testDataBuilder.getProPlan().getId(),
                    subscription.getUpgradePendingPlanId());
            assertTrue(invoice.getTotalAmount().compareTo(BigDecimal.ZERO) > 0);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    @DisplayName("an EMPLOYEE cannot start an upgrade")
    void employee_cannotUpgrade() throws Exception {
        mockMvc.perform(post("/api/v1/subscriptions/upgrade/pro")
                        .with(csrf())
                        .header(HttpHeaders.AUTHORIZATION, bearer(employee))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"billingCycle\":\"MONTHLY\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("a request without a body is rejected with 400")
    void missingBody_isBadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/subscriptions/upgrade/pro")
                        .with(csrf())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    private String bearer(User user) {
        return "Bearer " + jwtTokenProvider.generateToken(
                user.getId(), tenant.getId(), user.getRole().getId(), user.getTokenVersion());
    }
}

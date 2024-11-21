package com.billforge.billing.controller;

import com.billforge.app.exception.GlobalExceptionHandler;
import com.billforge.billing.dto.subscription.SubscriptionOrderResponse;
import com.billforge.billing.service.SubscriptionService;
import com.billforge.shared.enums.billing.BillingCycle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP contract for the upgrade endpoints without a Spring context or Docker.
 * Security filters are covered by the integration suite; this test pins the
 * request/response shape and bean validation.
 */
@DisplayName("Subscription upgrade HTTP contract")
class SubscriptionControllerHttpTest {

    private SubscriptionService subscriptionService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        subscriptionService = mock(SubscriptionService.class);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        mockMvc = MockMvcBuilders
                .standaloneSetup(new SubscriptionController(subscriptionService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .addPlaceholderValue("api.version", "v1")
                .build();
    }

    @Test
    @DisplayName("POST /upgrade/pro returns the Stripe order for the selected cycle")
    void upgradeToPro_returnsOrder() throws Exception {
        when(subscriptionService.initiateUpgradeToPro(any())).thenReturn(
                SubscriptionOrderResponse.builder()
                        .paymentIntentId("pi_upgrade")
                        .clientSecret("cs_upgrade")
                        .publishableKey("pk_test")
                        .amountCents(4900L)
                        .currency("USD")
                        .invoiceId(42L)
                        .invoiceNumber("INV-42")
                        .targetPlanName("Pro")
                        .billingCycle(BillingCycle.MONTHLY)
                        .chargeAmount(new BigDecimal("49.00"))
                        .build());

        mockMvc.perform(post("/api/v1/subscriptions/upgrade/pro")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"billingCycle\":\"MONTHLY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.paymentIntentId").value("pi_upgrade"))
                .andExpect(jsonPath("$.data.billingCycle").value("MONTHLY"))
                .andExpect(jsonPath("$.data.amountCents").value(4900));

        verify(subscriptionService).initiateUpgradeToPro(any());
    }

    @Test
    @DisplayName("a missing billingCycle is rejected before the service is called")
    void upgrade_missingCycle_isBadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/subscriptions/upgrade/enterprise")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorCode").value("VAL_6001"))
                .andExpect(jsonPath("$.fieldErrors.billingCycle").exists());

        verify(subscriptionService, never()).initiateUpgradeToEnterprise(any());
    }

    @Test
    @DisplayName("an unknown billing cycle is rejected as an invalid format")
    void upgrade_invalidCycle_isBadRequest() throws Exception {
        mockMvc.perform(post("/api/v1/subscriptions/upgrade/pro")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"billingCycle\":\"WEEKLY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VAL_6002"));

        verify(subscriptionService, never()).initiateUpgradeToPro(any());
    }
}

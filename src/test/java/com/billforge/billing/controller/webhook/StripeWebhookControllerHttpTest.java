package com.billforge.billing.controller.webhook;

import com.billforge.app.exception.GlobalExceptionHandler;
import com.billforge.billing.entity.StripeWebhookEvent;
import com.billforge.billing.service.PaymentService;
import com.billforge.billing.service.StripeWebhookEventService;
import com.billforge.shared.exception.ResourceException;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.service.TenantService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Webhook replay and failure contract without Docker. The Stripe signature is
 * generated with the same HMAC scheme the SDK verifies, so the real controller
 * signature check runs. The event ledger is mocked.
 */
@DisplayName("Stripe webhook HTTP replay contract")
class StripeWebhookControllerHttpTest {

    private static final String SECRET = "whsec_unit_test";
    private static final String PATH = "/api/v1/webhooks/stripe";
    private static final String PAYLOAD = """
            {
              "id": "evt_unit_1",
              "object": "event",
              "type": "payment_intent.succeeded",
              "data": {
                "object": {
                  "id": "pi_unit_1",
                  "metadata": { "tenantId": "7" }
                }
              }
            }
            """;

    private PaymentService paymentService;
    private StripeWebhookEventService webhookEventService;
    private TenantService tenantService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        paymentService = mock(PaymentService.class);
        webhookEventService = mock(StripeWebhookEventService.class);
        tenantService = mock(TenantService.class);

        StripeWebhookController controller =
                new StripeWebhookController(paymentService, tenantService, webhookEventService);
        ReflectionTestUtils.setField(controller, "webhookSecret", SECRET);

        mockMvc = MockMvcBuilders
                .standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .addPlaceholderValue("api.version", "v1")
                .build();
    }

    @AfterEach
    void tearDown() {
        com.billforge.shared.multitenancy.TenantContext.clear();
    }

    @Test
    @DisplayName("a replay of a PROCESSED event is acknowledged without touching payments")
    void processedReplay_isAcknowledgedWithoutSideEffects() throws Exception {
        when(webhookEventService.register(eq("evt_unit_1"), eq("payment_intent.succeeded"), any()))
                .thenReturn(new StripeWebhookEventService.Registration(
                        StripeWebhookEvent.builder().stripeEventId("evt_unit_1").build(),
                        false));

        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(PAYLOAD)
                        .header("Stripe-Signature", signature(PAYLOAD)))
                .andExpect(status().isOk())
                .andExpect(content().string("duplicate"));

        verify(paymentService, never()).handlePaymentSuccess(any());
        verify(webhookEventService, never()).markProcessed(any(), anyLong());
    }

    @Test
    @DisplayName("a first delivery is dispatched and marked PROCESSED")
    void firstDelivery_isProcessed() throws Exception {
        Tenant tenant = Tenant.builder().name("Acme").schemaName("schema_acme").build();
        ReflectionTestUtils.setField(tenant, "id", 7L);
        when(webhookEventService.register(eq("evt_unit_1"), eq("payment_intent.succeeded"), any()))
                .thenReturn(new StripeWebhookEventService.Registration(
                        StripeWebhookEvent.builder().stripeEventId("evt_unit_1").build(),
                        true));
        when(tenantService.getTenantById(7L)).thenReturn(tenant);

        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(PAYLOAD)
                        .header("Stripe-Signature", signature(PAYLOAD)))
                .andExpect(status().isOk())
                .andExpect(content().string("ok"));

        verify(paymentService).handlePaymentSuccess("pi_unit_1");
        verify(webhookEventService).markProcessed("evt_unit_1", 7L);
    }

    @Test
    @DisplayName("a missing payment returns a retryable status and records FAILED")
    void processingFailure_isRetryable() throws Exception {
        Tenant tenant = Tenant.builder().name("Acme").schemaName("schema_acme").build();
        ReflectionTestUtils.setField(tenant, "id", 7L);
        when(webhookEventService.register(eq("evt_unit_1"), eq("payment_intent.succeeded"), any()))
                .thenReturn(new StripeWebhookEventService.Registration(
                        StripeWebhookEvent.builder().stripeEventId("evt_unit_1").build(),
                        true));
        when(tenantService.getTenantById(7L)).thenReturn(tenant);
        doThrow(ResourceException.notFound("Payment", "pi_unit_1"))
                .when(paymentService).handlePaymentSuccess("pi_unit_1");

        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(PAYLOAD)
                        .header("Stripe-Signature", signature(PAYLOAD)))
                .andExpect(status().isNotFound());

        verify(webhookEventService).markFailed(eq("evt_unit_1"), eq(7L), any());
        verify(webhookEventService, never()).markProcessed(any(), anyLong());
    }

    @Test
    @DisplayName("an invalid signature is rejected before the event ledger is touched")
    void invalidSignature_isRejected() throws Exception {
        mockMvc.perform(post(PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(PAYLOAD)
                        .header("Stripe-Signature", "t=" + Instant.now().getEpochSecond()
                                + ",v1=deadbeef"))
                .andExpect(status().isBadRequest());

        verify(webhookEventService, never()).register(any(), any(), any());
    }

    private String signature(String payload) throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signed = timestamp + "." + payload;
        String hash = HexFormat.of().formatHex(
                mac.doFinal(signed.getBytes(StandardCharsets.UTF_8)));
        return "t=" + timestamp + ",v1=" + hash;
    }
}

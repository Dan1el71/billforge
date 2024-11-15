package com.billforge.integration;

import com.billforge.app.BillforgeApplication;
import com.billforge.billing.entity.Invoice;
import com.billforge.billing.entity.Payment;
import com.billforge.billing.entity.StripeWebhookEvent;
import com.billforge.billing.repository.InvoiceRepository;
import com.billforge.billing.repository.PaymentRepository;
import com.billforge.billing.repository.StripeWebhookEventRepository;
import com.billforge.shared.enums.billing.InvoiceStatus;
import com.billforge.shared.enums.billing.PaymentStatus;
import com.billforge.shared.enums.billing.StripeWebhookEventStatus;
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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * HTTP-level tests for the signed Stripe webhook.
 *
 * <p>These tests use the real security filter chain and the real controllers.
 * Unlike the older WebhookIntegrationTest they do not call the service
 * directly: signature verification, tenant routing, persistence of the event
 * ledger and the HTTP status returned to Stripe are all exercised.</p>
 */
@SpringBootTest(classes = BillforgeApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Stripe webhook HTTP contract")
class StripeWebhookHttpIntegrationTest {

    private static final String WEBHOOK_PATH = "/api/v1/webhooks/stripe";

    @Autowired private MockMvc mockMvc;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private StripeWebhookEventRepository webhookEventRepository;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private TestSchemaHelper testSchemaHelper;
    @Autowired private TestDataBuilder testDataBuilder;
    @Autowired private AsyncTestHelper asyncTestHelper;

    @Value("${stripe.webhook-secret}")
    private String webhookSecret;

    private String schemaA;
    private String schemaB;
    private Tenant tenantA;
    private Tenant tenantB;

    @BeforeEach
    void setUp() {
        schemaA = testSchemaHelper.createFreshSchema();
        tenantA = testDataBuilder.tenant().schemaName(schemaA).name("Tenant A").build();

        schemaB = testSchemaHelper.createFreshSchema();
        tenantB = testDataBuilder.tenant().schemaName(schemaB).name("Tenant B").build();
        TenantContext.clear();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        // The webhook path publishes in-process and outbox events. Let any
        // async listener finish before deleting the tenant or dropping its
        // schema; otherwise PostgreSQL can report a deadlock during DROP.
        asyncTestHelper.awaitIdle();
        webhookEventRepository.deleteAll();
        tenantRepository.delete(tenantA);
        tenantRepository.delete(tenantB);
        testSchemaHelper.dropSchema(schemaA);
        testSchemaHelper.dropSchema(schemaB);
    }

    @Test
    @DisplayName("valid signature, correct tenant: payment captured and event completed")
    void validSignature_correctTenant_capturesPayment() throws Exception {
        Payment payment = createPayment(tenantA, schemaA, "pi_http_ok", "INV-HTTP-001");
        String eventId = "evt_" + UUID.randomUUID();
        String payload = succeededPayload(eventId, "pi_http_ok", tenantA.getId());

        mockMvc.perform(post(WEBHOOK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload)
                        .header("Stripe-Signature", signature(payload)))
                .andExpect(status().isOk());

        TenantContext.setTenantId(tenantA.getId());
        TenantContext.setCurrentSchema(schemaA);
        try {
            assertEquals(PaymentStatus.SUCCEEDED,
                    paymentRepository.findById(payment.getId()).orElseThrow().getStatus());
            assertEquals(InvoiceStatus.PAID,
                    invoiceRepository.findById(payment.getInvoiceId()).orElseThrow().getStatus());
        } finally {
            TenantContext.clear();
        }

        StripeWebhookEvent event = webhookEventRepository.findByStripeEventId(eventId).orElseThrow();
        assertEquals(StripeWebhookEventStatus.PROCESSED, event.getStatus());
        assertEquals(tenantA.getId(), event.getTenantId());
        assertEquals(1, event.getAttempts());
        assertNotNull(event.getProcessedAt());
    }

    @Test
    @DisplayName("missing payment: 404 and event FAILED so Stripe retries")
    void missingPayment_returnsRetryableFailure() throws Exception {
        String eventId = "evt_" + UUID.randomUUID();
        String payload = succeededPayload(eventId, "pi_not_persisted", tenantA.getId());

        mockMvc.perform(post(WEBHOOK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload)
                        .header("Stripe-Signature", signature(payload)))
                .andExpect(status().isNotFound());

        StripeWebhookEvent event = webhookEventRepository.findByStripeEventId(eventId).orElseThrow();
        assertEquals(StripeWebhookEventStatus.FAILED, event.getStatus());
        assertEquals(tenantA.getId(), event.getTenantId());
        assertEquals(1, event.getAttempts());
        assertTrue(event.getLastError() != null && event.getLastError().contains("pi_not_persisted"));
    }

    @Test
    @DisplayName("replay: duplicate event id is acknowledged without processing twice")
    void replayedEvent_isIdempotent() throws Exception {
        Payment payment = createPayment(tenantA, schemaA, "pi_http_replay", "INV-HTTP-002");
        String eventId = "evt_" + UUID.randomUUID();
        String payload = succeededPayload(eventId, "pi_http_replay", tenantA.getId());
        String signature = signature(payload);

        mockMvc.perform(post(WEBHOOK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload)
                        .header("Stripe-Signature", signature))
                .andExpect(status().isOk());

        MvcResult replay = mockMvc.perform(post(WEBHOOK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload)
                        .header("Stripe-Signature", signature))
                .andExpect(status().isOk())
                .andReturn();

        assertTrue(replay.getResponse().getContentAsString().contains("duplicate"));

        TenantContext.setTenantId(tenantA.getId());
        TenantContext.setCurrentSchema(schemaA);
        try {
            Payment stored = paymentRepository.findById(payment.getId()).orElseThrow();
            assertEquals(PaymentStatus.SUCCEEDED, stored.getStatus());
        } finally {
            TenantContext.clear();
        }

        StripeWebhookEvent event = webhookEventRepository.findByStripeEventId(eventId).orElseThrow();
        assertEquals(StripeWebhookEventStatus.PROCESSED, event.getStatus());
        assertEquals(1, event.getAttempts(), "a processed replay must not increment attempts");
    }

    @Test
    @DisplayName("wrong tenant metadata cannot capture another tenant's payment")
    void wrongTenant_doesNotTouchOtherTenantPayment() throws Exception {
        Payment payment = createPayment(tenantA, schemaA, "pi_http_wrong_tenant", "INV-HTTP-003");
        String eventId = "evt_" + UUID.randomUUID();
        // Valid signature, but routes to tenant B where this intent does not exist.
        String payload = succeededPayload(eventId, "pi_http_wrong_tenant", tenantB.getId());

        mockMvc.perform(post(WEBHOOK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload)
                        .header("Stripe-Signature", signature(payload)))
                .andExpect(status().isNotFound());

        TenantContext.setTenantId(tenantA.getId());
        TenantContext.setCurrentSchema(schemaA);
        try {
            assertEquals(PaymentStatus.PENDING,
                    paymentRepository.findById(payment.getId()).orElseThrow().getStatus(),
                    "payment in tenant A must remain untouched when metadata points to tenant B");
        } finally {
            TenantContext.clear();
        }

        StripeWebhookEvent event = webhookEventRepository.findByStripeEventId(eventId).orElseThrow();
        assertEquals(StripeWebhookEventStatus.FAILED, event.getStatus());
        assertEquals(tenantB.getId(), event.getTenantId());
    }

    @Test
    @DisplayName("invalid signature is rejected before anything is persisted")
    void invalidSignature_isRejectedAndNotPersisted() throws Exception {
        String eventId = "evt_" + UUID.randomUUID();
        String payload = succeededPayload(eventId, "pi_http_bad_sig", tenantA.getId());

        mockMvc.perform(post(WEBHOOK_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload)
                        .header("Stripe-Signature", "t=" + Instant.now().getEpochSecond() + ",v1=deadbeef"))
                .andExpect(status().isBadRequest());

        assertTrue(webhookEventRepository.findByStripeEventId(eventId).isEmpty());
    }

    private Payment createPayment(Tenant tenant, String schema, String intentId, String invoiceNumber) {
        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);

        var subscription = testDataBuilder.subscription()
                .plan(testDataBuilder.getProPlan())
                .build();

        Invoice invoice = invoiceRepository.save(Invoice.builder()
                .subscriptionId(subscription.getId())
                .invoiceNumber(invoiceNumber)
                .status(InvoiceStatus.OPEN)
                .subtotal(new BigDecimal("999"))
                .taxAmount(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("999"))
                .currency("USD")
                .build());

        Payment payment = paymentRepository.save(Payment.builder()
                .invoiceId(invoice.getId())
                .amount(new BigDecimal("999"))
                .currency("USD")
                .status(PaymentStatus.PENDING)
                .stripePaymentIntentId(intentId)
                .idempotencyKey("webhook-http-" + invoice.getId())
                .retryCount(0)
                .build());

        TenantContext.clear();
        return payment;
    }

    private String succeededPayload(String eventId, String paymentIntentId, Long tenantId) {
        return """
                {
                  "id": "%s",
                  "object": "event",
                  "api_version": "2024-06-20",
                  "created": %d,
                  "type": "payment_intent.succeeded",
                  "data": {
                    "object": {
                      "id": "%s",
                      "object": "payment_intent",
                      "metadata": { "tenantId": "%d" }
                    }
                  }
                }
                """.formatted(eventId, Instant.now().getEpochSecond(), paymentIntentId, tenantId);
    }

    private String signature(String payload) throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        String signedPayload = timestamp + "." + payload;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String digest = HexFormat.of().formatHex(
                mac.doFinal(signedPayload.getBytes(StandardCharsets.UTF_8)));
        return "t=" + timestamp + ",v1=" + digest;
    }
}

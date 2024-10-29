package com.billforge.billing.controller.webhook;

import com.billforge.billing.service.PaymentService;
import com.billforge.shared.exception.PaymentException;
import com.billforge.shared.exception.ResourceException;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.service.TenantService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.model.Event;
import com.stripe.net.Webhook;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Handles inbound Stripe webhook events.
 *
 * Security model:
 *  - This endpoint is PUBLIC (no JWT) - Stripe calls it from its servers.
 *  - Every request is authenticated with the Stripe-Signature header before
 *    any business logic runs.
 *  - The tenant is resolved from the PaymentIntent metadata written by
 *    {@code StripePaymentGateway#createPaymentIntent}. Without a resolvable
 *    tenant the request is rejected, because processing it in the default
 *    schema would leak data across tenants.
 *  - TenantContext is always cleared in a finally block.
 *  - Non-2xx responses tell Stripe to retry the event. Only successfully
 *    processed or explicitly ignored events return 200.
 */
@RestController
@RequestMapping("/api/${api.version}/webhooks")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Webhooks", description = "Stripe inbound webhook receiver")
public class StripeWebhookController {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final PaymentService paymentService;
    private final TenantService tenantService;

    @Value("${stripe.webhook-secret}")
    private String webhookSecret;

    // ── POST /api/webhooks/stripe ─────────────────────────────────────────────

    @PostMapping("/stripe")
    @Operation(
            summary = "Stripe webhook receiver",
            description = "Receives and processes Stripe webhook events. " +
                    "Authenticated with the Stripe-Signature header. " +
                    "Returns 4xx/5xx when the event cannot be routed or processed so Stripe retries.")
    public ResponseEntity<String> handleWebhook(
            @RequestBody String payload,
            @RequestHeader("Stripe-Signature") String signature) {

        Event event = verifySignature(payload, signature);
        String eventType = event.getType();

        log.info("Stripe webhook received: event={}", eventType);

        if (!isHandledEvent(eventType)) {
            log.debug("Unhandled Stripe event type: {}", eventType);
            return ResponseEntity.ok("ignored");
        }

        JsonNode object;
        try {
            object = MAPPER.readTree(payload).path("data").path("object");
        } catch (Exception e) {
            log.error("Stripe webhook payload is not valid JSON: {}", e.getMessage());
            throw ResourceException.invalid("Malformed Stripe webhook payload");
        }

        Long tenantId = resolveTenantId(object);
        if (tenantId == null) {
            log.warn("Stripe webhook rejected: missing or invalid tenantId metadata, event={}", eventType);
            throw ResourceException.invalid(
                    "Stripe event is missing the tenantId metadata required to route it");
        }

        Tenant tenant = tenantService.getTenantById(tenantId);
        TenantContext.setTenantId(tenantId);
        TenantContext.setCurrentSchema(tenant.getSchemaName());

        try {
            switch (eventType) {
                case "payment_intent.succeeded" -> {
                    String paymentIntentId = object.path("id").asText();
                    paymentService.handlePaymentSuccess(paymentIntentId);
                    log.info("Payment succeeded handled: tenantId={}, paymentIntentId={}",
                            tenantId, paymentIntentId);
                }
                case "payment_intent.payment_failed" -> {
                    String paymentIntentId = object.path("id").asText();
                    JsonNode error = object.path("last_payment_error");
                    String failureCode = error.path("code").asText("UNKNOWN");
                    String failureMsg = error.path("message").asText("Payment failed");
                    paymentService.handlePaymentFailure(paymentIntentId, failureCode, failureMsg);
                    log.info("Payment failure handled: tenantId={}, paymentIntentId={}, code={}",
                            tenantId, paymentIntentId, failureCode);
                }
                default -> throw new IllegalStateException("Unhandled event reached dispatch: " + eventType);
            }
        } catch (Exception e) {
            // Do not acknowledge the event: Stripe will retry with backoff. A 2xx here
            // would silently lose a payment notification.
            log.error("Error processing Stripe event={} for tenantId={}: {}",
                    eventType, tenantId, e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body("processing_failed");
        } finally {
            TenantContext.clear();
        }

        return ResponseEntity.ok("ok");
    }

    private boolean isHandledEvent(String eventType) {
        return "payment_intent.succeeded".equals(eventType)
                || "payment_intent.payment_failed".equals(eventType);
    }

    private Long resolveTenantId(JsonNode object) {
        JsonNode metadata = object.path("metadata");
        if (metadata.isMissingNode() || metadata.isNull()) {
            return null;
        }
        JsonNode tenantNode = metadata.path("tenantId");
        if (tenantNode.isMissingNode() || tenantNode.isNull()) {
            return null;
        }
        try {
            long tenantId = Long.parseLong(tenantNode.asText());
            return tenantId > 0 ? tenantId : null;
        } catch (NumberFormatException e) {
            log.warn("Stripe webhook metadata contains a non-numeric tenantId: {}", tenantNode.asText());
            return null;
        }
    }

    private Event verifySignature(String payload, String signature) {
        try {
            return Webhook.constructEvent(payload, signature, webhookSecret);
        } catch (SignatureVerificationException e) {
            log.warn("Stripe webhook signature verification FAILED");
            throw PaymentException.invalidSignature();
        } catch (Exception e) {
            log.error("Stripe signature verification error: {}", e.getMessage());
            throw PaymentException.invalidSignature();
        }
    }
}

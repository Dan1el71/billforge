package com.billforge.billing.controller.webhook;

import com.billforge.billing.service.PaymentService;
import com.billforge.billing.service.StripeWebhookEventService;
import com.billforge.shared.exception.BaseException;
import com.billforge.shared.exception.ErrorCode;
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
 * Security and delivery model:
 *  - This endpoint is PUBLIC (no JWT) - Stripe calls it from its servers.
 *  - Every request is authenticated with the Stripe-Signature header before
 *    any business logic runs.
 *  - The event is persisted in public.stripe_webhook_events before the tenant
 *    is resolved, so a crash between acknowledgement and processing cannot
 *    lose the delivery.
 *  - The tenant is resolved from PaymentIntent metadata. Without a valid
 *    tenant the event fails and Stripe retries.
 *  - A replay of an already PROCESSED event id returns 200 without charging
 *    or upgrading twice.
 *  - TenantContext is always cleared in a finally block.
 *  - Non-2xx responses tell Stripe to retry the event; a missing payment is
 *    never acknowledged with 200.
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
    private final StripeWebhookEventService webhookEventService;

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

        log.info("Stripe webhook received: event={}, id={}", eventType, event.getId());

        if (!isHandledEvent(eventType)) {
            log.debug("Unhandled Stripe event type: {}", eventType);
            return ResponseEntity.ok("ignored");
        }

        if (event.getId() == null || event.getId().isBlank()) {
            throw ResourceException.invalid("Stripe event is missing its id");
        }

        // Persist first: the HTTP request must not be acknowledged until the
        // delivery has a durable row, otherwise a crash loses the payment.
        StripeWebhookEventService.Registration registration =
                webhookEventService.register(event.getId(), eventType, payload);
        if (!registration.shouldProcess()) {
            return ResponseEntity.ok("duplicate");
        }

        Long tenantId = null;
        try {
            JsonNode object = parseEventObject(payload);
            tenantId = resolveTenantId(object);
            if (tenantId == null) {
                throw ResourceException.invalid(
                        "Stripe event is missing the tenantId metadata required to route it");
            }

            Tenant tenant = tenantService.getTenantById(tenantId);
            TenantContext.setTenantId(tenantId);
            TenantContext.setCurrentSchema(tenant.getSchemaName());

            dispatch(eventType, object);
            webhookEventService.markProcessed(event.getId(), tenantId);
            log.info("Stripe event processed: id={}, type={}, tenantId={}",
                    event.getId(), eventType, tenantId);
            return ResponseEntity.ok("ok");
        } catch (BaseException e) {
            // Expected routing/business failures: persist the reason and return
            // a non-2xx so Stripe retries. A missing payment is the classic case.
            webhookEventService.markFailed(event.getId(), tenantId, e.getMessage());
            log.warn("Stripe event rejected: id={}, type={}, tenantId={}, code={}, reason={}",
                    event.getId(), eventType, tenantId, e.getErrorCode().getCode(), e.getMessage());
            return ResponseEntity.status(statusFor(e.getErrorCode()))
                    .body("processing_failed:" + e.getErrorCode().getCode());
        } catch (Exception e) {
            webhookEventService.markFailed(event.getId(), tenantId, e.getMessage());
            log.error("Error processing Stripe event={} for tenantId={}: {}",
                    eventType, tenantId, e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body("processing_failed");
        } finally {
            TenantContext.clear();
        }
    }

    private JsonNode parseEventObject(String payload) {
        try {
            return MAPPER.readTree(payload).path("data").path("object");
        } catch (Exception e) {
            throw ResourceException.invalid("Malformed Stripe webhook payload");
        }
    }

    private void dispatch(String eventType, JsonNode object) {
        switch (eventType) {
            case "payment_intent.succeeded" -> {
                String paymentIntentId = object.path("id").asText();
                paymentService.handlePaymentSuccess(paymentIntentId);
                log.info("Payment succeeded handled: tenantId={}, paymentIntentId={}",
                        TenantContext.getTenantId(), paymentIntentId);
            }
            case "payment_intent.payment_failed" -> {
                String paymentIntentId = object.path("id").asText();
                JsonNode error = object.path("last_payment_error");
                String failureCode = error.path("code").asText("UNKNOWN");
                String failureMsg = error.path("message").asText("Payment failed");
                paymentService.handlePaymentFailure(paymentIntentId, failureCode, failureMsg);
                log.info("Payment failure handled: tenantId={}, paymentIntentId={}, code={}",
                        TenantContext.getTenantId(), paymentIntentId, failureCode);
            }
            default -> throw new IllegalStateException("Unhandled event reached dispatch: " + eventType);
        }
    }

    private HttpStatus statusFor(ErrorCode code) {
        return switch (code) {
            // The payment may not exist yet (or the tenant is wrong). Stripe
            // retries any non-2xx delivery, so 404/503 are safe and explicit.
            case RESOURCE_NOT_FOUND, TENANT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case RESOURCE_INVALID, INVALID_FORMAT -> HttpStatus.BAD_REQUEST;
            default -> HttpStatus.SERVICE_UNAVAILABLE;
        };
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

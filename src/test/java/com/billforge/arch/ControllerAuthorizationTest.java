package com.billforge.arch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Fast security guard: every mutating platform/admin/business endpoint must
 * carry an explicit method-security rule. Self-service auth/onboarding/profile
 * endpoints are allow-listed because they are scoped to the authenticated user
 * or are public by design.
 */
@DisplayName("Controller authorization annotations")
class ControllerAuthorizationTest {

    private static final List<String> ALLOWED_WITHOUT_PREAUTHORIZE = List.of(
            "com.billforge.auth.controller.auth.AuthController",
            "com.billforge.auth.controller.auth.AdminAuthController",
            "com.billforge.auth.controller.platform.UserController#updateMyProfile",
            "com.billforge.billing.controller.webhook.StripeWebhookController",
            "com.billforge.tenant.controller.OnboardingController"
    );

    private static final List<String> CONTROLLERS = List.of(
            "com.billforge.billing.controller.SubscriptionController",
            "com.billforge.billing.controller.PaymentController",
            "com.billforge.billing.controller.InvoiceController",
            "com.billforge.admin.controller.AdminTenantController",
            "com.billforge.admin.controller.AdminUserController",
            "com.billforge.admin.controller.AdminMetricsController",
            "com.billforge.admin.controller.AuditLogController",
            "com.billforge.tenant.controller.platform.PlanController",
            "com.billforge.tenant.controller.TenantController",
            "com.billforge.business.customer.controller.CustomerController",
            "com.billforge.business.product.controller.ProductController",
            "com.billforge.business.invoice.controller.BusinessInvoiceController",
            "com.billforge.business.payment.controller.BusinessPaymentController",
            "com.billforge.business.report.controller.BusinessReportController",
            "com.billforge.auth.controller.platform.UserController",
            "com.billforge.auth.controller.platform.RoleController",
            "com.billforge.auth.controller.platform.PermissionController"
    );

    @Test
    @DisplayName("mutating endpoints are protected by @PreAuthorize")
    void mutatingEndpointsHavePreAuthorize() throws Exception {
        List<String> violations = new ArrayList<>();

        for (String className : CONTROLLERS) {
            Class<?> controller = Class.forName(className);
            boolean classLevel = controller.isAnnotationPresent(PreAuthorize.class);
            for (Method method : controller.getDeclaredMethods()) {
                if (!isMutating(method)) {
                    continue;
                }
                String id = className + "#" + method.getName();
                if (ALLOWED_WITHOUT_PREAUTHORIZE.contains(className)
                        || ALLOWED_WITHOUT_PREAUTHORIZE.contains(id)) {
                    continue;
                }
                if (!classLevel && !method.isAnnotationPresent(PreAuthorize.class)) {
                    violations.add(id);
                }
            }
        }

        assertTrue(violations.isEmpty(),
                "Mutating endpoints without @PreAuthorize:\n  " + String.join("\n  ", violations));
    }

    private boolean isMutating(Method method) {
        for (Annotation annotation : method.getAnnotations()) {
            if (annotation instanceof PostMapping
                    || annotation instanceof PutMapping
                    || annotation instanceof PatchMapping
                    || annotation instanceof DeleteMapping) {
                return true;
            }
        }
        return false;
    }
}

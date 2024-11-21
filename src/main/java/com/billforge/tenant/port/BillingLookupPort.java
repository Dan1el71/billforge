package com.billforge.tenant.port;

import com.billforge.shared.enums.billing.SubscriptionStatus;
import com.billforge.shared.enums.billing.UsageMetric;

import java.time.Instant;
import java.util.Optional;

/**
 * Read-only view of the tenant's billing state.
 *
 * <p>The tenant module must not reach into billing repositories or entities.
 * This port is implemented by the billing module and keeps the dependency
 * direction explicit: tenant -&gt; port, billing -&gt; port implementation.</p>
 */
public interface BillingLookupPort {

    Optional<ActiveSubscription> findActiveSubscription();

    long sumUsage(UsageMetric metric, Instant periodStart, Instant periodEnd);

    record ActiveSubscription(
            Long planId,
            SubscriptionStatus status,
            Instant currentPeriodStart,
            Instant currentPeriodEnd,
            Instant trialEnd) {
    }
}

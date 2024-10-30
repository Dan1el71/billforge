package com.billforge.billing.adapter;

import com.billforge.billing.entity.Subscription;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.billing.repository.UsageRecordRepository;
import com.billforge.shared.enums.billing.SubscriptionStatus;
import com.billforge.shared.enums.billing.UsageMetric;
import com.billforge.tenant.port.BillingLookupPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Billing-side implementation of the tenant read port. All repository and
 * entity knowledge stays inside the billing module.
 */
@Component
@RequiredArgsConstructor
public class BillingLookupAdapter implements BillingLookupPort {

    private final SubscriptionRepository subscriptionRepository;
    private final UsageRecordRepository usageRecordRepository;

    @Override
    public Optional<ActiveSubscription> findActiveSubscription() {
        return subscriptionRepository
                .findFirstByStatusIn(List.of(SubscriptionStatus.ACTIVE, SubscriptionStatus.TRIALING))
                .map(this::toSnapshot);
    }

    @Override
    public long sumUsage(UsageMetric metric, Instant periodStart, Instant periodEnd) {
        if (periodStart == null || periodEnd == null) {
            return 0L;
        }
        return usageRecordRepository
                .sumQuantityByMetricTypeAndBillingPeriodStartAndBillingPeriodEnd(
                        metric, periodStart, periodEnd);
    }

    private ActiveSubscription toSnapshot(Subscription subscription) {
        return new ActiveSubscription(
                subscription.getPlanId(),
                subscription.getStatus(),
                subscription.getCurrentPeriodStart(),
                subscription.getCurrentPeriodEnd(),
                subscription.getTrialEnd());
    }
}

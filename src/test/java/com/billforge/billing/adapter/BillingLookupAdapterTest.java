package com.billforge.billing.adapter;

import com.billforge.billing.entity.Subscription;
import com.billforge.billing.repository.SubscriptionRepository;
import com.billforge.billing.repository.UsageRecordRepository;
import com.billforge.shared.enums.billing.SubscriptionStatus;
import com.billforge.shared.enums.billing.UsageMetric;
import com.billforge.tenant.port.BillingLookupPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Billing lookup port adapter")
class BillingLookupAdapterTest {

    @Test
    @DisplayName("maps the active subscription to the tenant-facing snapshot")
    void findActiveSubscription_mapsSnapshot() {
        SubscriptionRepository subscriptions = mock(SubscriptionRepository.class);
        UsageRecordRepository usage = mock(UsageRecordRepository.class);
        BillingLookupAdapter adapter = new BillingLookupAdapter(subscriptions, usage);

        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        Instant end = Instant.parse("2026-02-01T00:00:00Z");
        Subscription subscription = Subscription.builder()
                .planId(2L)
                .status(SubscriptionStatus.ACTIVE)
                .currentPeriodStart(start)
                .currentPeriodEnd(end)
                .build();
        when(subscriptions.findFirstByStatusIn(any())).thenReturn(Optional.of(subscription));

        BillingLookupPort.ActiveSubscription snapshot =
                adapter.findActiveSubscription().orElseThrow();

        assertEquals(2L, snapshot.planId());
        assertEquals(SubscriptionStatus.ACTIVE, snapshot.status());
        assertEquals(start, snapshot.currentPeriodStart());
        assertEquals(end, snapshot.currentPeriodEnd());
    }

    @Test
    @DisplayName("usage aggregation is delegated and null periods are safe")
    void sumUsage_delegatesAndGuardsNulls() {
        SubscriptionRepository subscriptions = mock(SubscriptionRepository.class);
        UsageRecordRepository usage = mock(UsageRecordRepository.class);
        BillingLookupAdapter adapter = new BillingLookupAdapter(subscriptions, usage);
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        Instant end = Instant.parse("2026-02-01T00:00:00Z");
        when(usage.sumQuantityByMetricTypeAndBillingPeriodStartAndBillingPeriodEnd(
                UsageMetric.API_CALLS, start, end)).thenReturn(123L);

        assertEquals(123L, adapter.sumUsage(UsageMetric.API_CALLS, start, end));
        verify(usage).sumQuantityByMetricTypeAndBillingPeriodStartAndBillingPeriodEnd(
                UsageMetric.API_CALLS, start, end);

        assertEquals(0L, adapter.sumUsage(UsageMetric.API_CALLS, null, end));
        assertTrue(adapter.findActiveSubscription().isEmpty());
    }
}

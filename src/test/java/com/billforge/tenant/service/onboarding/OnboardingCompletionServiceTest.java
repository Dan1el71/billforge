package com.billforge.tenant.service.onboarding;

import com.billforge.billing.event.outbox.OutboxEventPublisher;
import com.billforge.billing.service.SubscriptionService;
import com.billforge.shared.enums.billing.BillingCycle;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.tenant.entity.Plan;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.entity.TenantOnboarding;
import com.billforge.tenant.repository.TenantOnboardingRepository;
import com.billforge.tenant.repository.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Onboarding completion transaction")
class OnboardingCompletionServiceTest {

    private TenantRepository tenantRepository;
    private TenantOnboardingRepository onboardingRepository;
    private SubscriptionService subscriptionService;
    private TenantActivationService activationService;
    private OutboxEventPublisher outboxEventPublisher;
    private RecordingTransactionManager transactionManager;
    private OnboardingCompletionService service;
    private Tenant tenant;
    private TenantOnboarding onboarding;
    private Plan plan;

    @BeforeEach
    void setUp() {
        tenantRepository = mock(TenantRepository.class);
        onboardingRepository = mock(TenantOnboardingRepository.class);
        subscriptionService = mock(SubscriptionService.class);
        activationService = mock(TenantActivationService.class);
        outboxEventPublisher = mock(OutboxEventPublisher.class);
        transactionManager = new RecordingTransactionManager();
        service = new OnboardingCompletionService(
                tenantRepository,
                onboardingRepository,
                subscriptionService,
                activationService,
                new TransactionTemplate(transactionManager),
                outboxEventPublisher);

        tenant = Tenant.builder()
                .name("Acme")
                .schemaName("schema_acme_1795627312011")
                .ownerEmail("owner@acme.test")
                .build();
        tenant.setId(7L);
        onboarding = TenantOnboarding.builder().tenantId(7L).build();
        onboarding.setId(11L);
        plan = Plan.builder().code("PRO").name("Pro").displayName("Pro").build();
        plan.setId(3L);

        when(tenantRepository.findById(7L)).thenReturn(Optional.of(tenant));
        when(onboardingRepository.findByTenantId(7L)).thenReturn(Optional.of(onboarding));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("subscription and activation run in one committed transaction")
    void completeOnboarding_commitsSubscriptionAndActivationTogether() {
        service.completeOnboarding(7L, plan, BillingCycle.MONTHLY);

        var inOrder = inOrder(subscriptionService, activationService, outboxEventPublisher);
        inOrder.verify(subscriptionService).startTrial(3L);
        inOrder.verify(activationService).activate(tenant, onboarding, plan);
        inOrder.verify(outboxEventPublisher).save(any(), eq("Tenant"), eq(7L));

        assertTrue(transactionManager.committed);
        assertFalse(transactionManager.rolledBack);
        assertEquals(7L, TenantContext.getTenantId());
        assertEquals("schema_acme_1795627312011", TenantContext.getSchemaName());
    }

    @Test
    @DisplayName("a failure while activating rolls back the subscription transaction")
    void completeOnboarding_rollsBackWhenActivationFails() {
        org.mockito.Mockito.doThrow(new IllegalStateException("activation failed"))
                .when(activationService).activate(tenant, onboarding, plan);

        assertThrows(IllegalStateException.class,
                () -> service.completeOnboarding(7L, plan, BillingCycle.MONTHLY));

        assertTrue(transactionManager.rolledBack);
        assertFalse(transactionManager.committed);
        verify(subscriptionService).startTrial(3L);
        verify(outboxEventPublisher, never()).save(any(), any(), any());
    }

    @Test
    @DisplayName("a failure while creating the subscription never activates the tenant")
    void completeOnboarding_doesNotActivateWhenSubscriptionFails() {
        when(subscriptionService.startTrial(3L))
                .thenThrow(new IllegalStateException("subscription failed"));

        assertThrows(IllegalStateException.class,
                () -> service.completeOnboarding(7L, plan, BillingCycle.MONTHLY));

        assertTrue(transactionManager.rolledBack);
        assertFalse(transactionManager.committed);
        verify(activationService, never()).activate(any(), any(), any());
        verify(outboxEventPublisher, never()).save(any(), any(), any());
    }

    @Test
    @DisplayName("the tenant context is set before the transaction starts")
    void completeOnboarding_setsContextBeforeOpeningTransaction() {
        service.completeOnboarding(7L, plan, BillingCycle.MONTHLY);

        // The recording manager is asked for a transaction after the context
        // is set: this is what makes Hibernate acquire a tenant connection.
        assertEquals("schema_acme_1795627312011", transactionManager.schemaAtBegin);
        assertEquals(7L, transactionManager.tenantAtBegin);
    }

    private static class RecordingTransactionManager extends AbstractPlatformTransactionManager {

        private boolean committed;
        private boolean rolledBack;
        private String schemaAtBegin;
        private Long tenantAtBegin;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            schemaAtBegin = TenantContext.getSchemaName();
            tenantAtBegin = TenantContext.getTenantId();
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            committed = true;
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rolledBack = true;
        }
    }
}

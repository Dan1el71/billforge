package com.billforge.tenant.service.onboarding;

import com.billforge.shared.enums.auth.Status;
import com.billforge.tenant.entity.Plan;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.entity.TenantOnboarding;
import com.billforge.tenant.repository.TenantOnboardingRepository;
import com.billforge.tenant.repository.TenantRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Activates a tenant in the public schema.
 *
 * <p>This bean exists so the activation can join the transaction opened by
 * {@link OnboardingCompletionService} through a Spring proxy. Keeping the
 * method in the same class and calling it with {@code this.activateTenant()}
 * bypassed the transactional proxy and committed the tenant and onboarding
 * rows independently from the subscription.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TenantActivationService {

    private final TenantRepository tenantRepository;
    private final TenantOnboardingRepository onboardingRepository;

    @Transactional
    public void activate(Tenant tenant, TenantOnboarding onboarding, Plan plan) {
        tenant.setStatus(Status.ACTIVE);
        tenant.setOnboardingStep(3);
        tenant.setPlan(plan);
        tenantRepository.save(tenant);

        onboarding.setCompletedAt(Instant.now());
        onboardingRepository.save(onboarding);

        log.debug("Tenant activated in public schema: tenantId={}", tenant.getId());
    }
}

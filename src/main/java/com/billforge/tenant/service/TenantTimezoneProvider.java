package com.billforge.tenant.service;

import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.tenant.entity.TenantOnboarding;
import com.billforge.tenant.repository.TenantOnboardingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * Resolves the display time zone for a tenant.
 *
 * The tenant Stores its IANA zone on {@code public.tenant_onboarding.timezone}.
 * Emails and PDFs must use that zone instead of a hard-coded region. When the
 * tenant has no zone configured, has an invalid value, or the lookup fails, the
 * safe default is UTC - never a business-specific zone such as America/New_York.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TenantTimezoneProvider {

    public static final ZoneId DEFAULT_ZONE = ZoneOffset.UTC;

    private final TenantOnboardingRepository onboardingRepository;

    /**
     * Returns the configured zone for the tenant, falling back to UTC.
     */
    public ZoneId getZoneId(Long tenantId) {
        if (tenantId == null) {
            return DEFAULT_ZONE;
        }
        try {
            Optional<TenantOnboarding> onboarding = onboardingRepository.findByTenantId(tenantId);
            return onboarding
                    .map(TenantOnboarding::getTimezone)
                    .filter(StringUtils::hasText)
                    .map(this::resolveOrFallback)
                    .orElse(DEFAULT_ZONE);
        } catch (Exception e) {
            log.warn("Failed to resolve timezone for tenantId={} - falling back to UTC: {}",
                    tenantId, e.getMessage());
            return DEFAULT_ZONE;
        }
    }

    /**
     * Returns the zone of the tenant bound to the current request/thread.
     */
    public ZoneId getCurrentTenantZone() {
        return getZoneId(TenantContext.getTenantId());
    }

    /**
     * Resolves a raw IANA identifier to a {@link ZoneId}, falling back to UTC.
     */
    public ZoneId resolveOrFallback(String timezone) {
        if (!StringUtils.hasText(timezone)) {
            return DEFAULT_ZONE;
        }
        try {
            return ZoneId.of(timezone.trim());
        } catch (DateTimeException e) {
            log.warn("Tenant has invalid timezone '{}' - falling back to UTC", timezone);
            return DEFAULT_ZONE;
        }
    }

    /**
     * Validates a raw IANA identifier without throwing.
     */
    public static boolean isValid(String timezone) {
        if (!StringUtils.hasText(timezone)) {
            return false;
        }
        try {
            ZoneId.of(timezone.trim());
            return true;
        } catch (DateTimeException e) {
            return false;
        }
    }
}

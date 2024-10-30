package com.billforge.billing.repository;

import com.billforge.billing.entity.Subscription;
import com.billforge.shared.enums.billing.SubscriptionStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface SubscriptionRepository extends JpaRepository<Subscription, Long> {

    // ── Existing methods (unchanged) ──────────────────────────────────────────

    Optional<Subscription> findFirstByStatusIn(List<SubscriptionStatus> statuses);

    List<Subscription> findAllByStatusAndCurrentPeriodEndBefore(
            SubscriptionStatus status, Instant threshold);

    List<Subscription> findAllByStatusAndTrialEndBefore(
            SubscriptionStatus status, Instant threshold);

    long countByStatus(SubscriptionStatus status);

    // ── New: upgrade activation lookup ────────────────────────────────────────

    /**
     * Finds the subscription that has a pending upgrade linked to the given invoice.
     *
     * Called by SubscriptionService.activateUpgradeAfterPayment(Long invoiceId)
     * after PaymentService verifies the Stripe payment.
     *
     * This is the bridge between the payment world (invoice paid) and the
     * subscription world (plan upgrade takes effect). The subscriptionId is not
     * stored on the Invoice entity - we link via upgradePendingInvoiceId instead
     * to keep the billing flow loosely coupled.
     *
     * Spring Data derives the query automatically from the field name:
     *   WHERE upgrade_pending_invoice_id = ? AND deleted = false
     * (deleted = false is enforced by @SQLRestriction on the entity)
     */
    Optional<Subscription> findByUpgradePendingInvoiceId(Long invoiceId);

    /**
     * Same lookup as {@link #findByUpgradePendingInvoiceId(Long)} but takes a
     * row lock. Payment verification and webhook delivery can race; the lock
     * ensures only the first delivery activates the upgrade and the duplicate
     * observes the cleared pending fields once it acquires the lock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Subscription s WHERE s.upgradePendingInvoiceId = :invoiceId")
    Optional<Subscription> findByUpgradePendingInvoiceIdForUpdate(@Param("invoiceId") Long invoiceId);

    // ── New: scheduler - process scheduled downgrades at period end ───────────

    /**
     * Finds ACTIVE subscriptions that have a scheduled downgrade AND whose
     * current billing period has already ended.
     *
     * Called by SubscriptionExpiryJob (hourly) to execute pending downgrades.
     * Only ACTIVE subscriptions are checked - CANCELLED/EXPIRED don't need
     * downgrade processing.
     */
    List<Subscription> findAllByStatusAndScheduledDowngradePlanIdIsNotNullAndCurrentPeriodEndBefore(
            SubscriptionStatus status, Instant now);

    // ── Scheduler - cancel-at-period-end ─────────────────────────────────────

    /**
     * Finds ACTIVE subscriptions with cancelAtPeriodEnd=true AND currentPeriodEnd < now.
     *
     * Called by SubscriptionCancelJob (hourly) to execute end-of-period cancellations.
     */
    List<Subscription> findAllByCancelAtPeriodEndTrueAndCurrentPeriodEndBefore(Instant now);
}

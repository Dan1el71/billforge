package com.billforge.billing.repository;

import com.billforge.billing.entity.OutboxDelivery;
import com.billforge.billing.entity.OutboxDeliveryStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface OutboxDeliveryRepository extends JpaRepository<OutboxDelivery, Long> {

    List<OutboxDelivery> findByOutboxEventIdOrderByIdAsc(Long outboxEventId);

    long countByStatus(OutboxDeliveryStatus status);
}

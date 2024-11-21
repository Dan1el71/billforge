package com.billforge.integration;

import com.billforge.admin.entity.AuditLog;
import com.billforge.admin.repository.AuditLogRepository;
import com.billforge.app.BillforgeApplication;
import com.billforge.billing.entity.OutboxDelivery;
import com.billforge.billing.entity.OutboxDeliveryStatus;
import com.billforge.billing.repository.OutboxDeliveryRepository;
import com.billforge.billing.repository.OutboxEventRepository;
import com.billforge.billing.scheduler.outbox.OutboxEventProcessor;
import com.billforge.shared.enums.audit.AuditAction;
import com.billforge.shared.enums.audit.AuditEntityType;
import com.billforge.shared.event.audit.AuditLogEvent;
import com.billforge.shared.event.outbox.OutboxEvent;
import com.billforge.shared.event.outbox.OutboxStatus;
import com.billforge.shared.multitenancy.TenantContext;
import com.billforge.support.TestDataBuilder;
import com.billforge.support.TestSchemaHelper;
import com.billforge.tenant.entity.Tenant;
import com.billforge.tenant.repository.TenantRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real-schema check for the V23 delivery ledger and the audit consumer.
 * Runs in the Testcontainers suite (CI), not in the Docker-free unit run.
 */
@SpringBootTest(classes = BillforgeApplication.class)
@ActiveProfiles("test")
@DisplayName("Outbox delivery ledger integration")
class OutboxDeliveryIntegrationTest {

    @Autowired private OutboxEventProcessor processor;
    @Autowired private OutboxEventRepository outboxRepository;
    @Autowired private OutboxDeliveryRepository deliveryRepository;
    @Autowired private AuditLogRepository auditLogRepository;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private TestSchemaHelper testSchemaHelper;
    @Autowired private TestDataBuilder testDataBuilder;
    @Autowired private ObjectMapper objectMapper;

    private String schema;
    private Tenant tenant;

    @BeforeEach
    void setUp() {
        schema = testSchemaHelper.createFreshSchema();
        tenant = testDataBuilder.tenant().schemaName(schema).name("Outbox IT").build();
        TenantContext.clear();
        TenantContext.setTenantId(tenant.getId());
        TenantContext.setCurrentSchema(schema);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        tenantRepository.delete(tenant);
        testSchemaHelper.dropSchema(schema);
    }

    @Test
    @DisplayName("an audit event is delivered, acknowledged and the event becomes PROCESSED")
    void auditEvent_isDeliveredDurably() throws Exception {
        AuditLogEvent audit = AuditLogEvent.builder()
                .action(AuditAction.UPDATE)
                .entityType(AuditEntityType.TENANT)
                .entityId(tenant.getId())
                .entityName(tenant.getName())
                .contextTenantId(tenant.getId())
                .contextTenantName(tenant.getName())
                .description("outbox integration audit")
                .module("TEST")
                .build();

        OutboxEvent event = outboxRepository.save(OutboxEvent.builder()
                .eventType("AUDIT_UPDATE")
                .aggregateType("Tenant")
                .aggregateId(String.valueOf(tenant.getId()))
                .eventClass(AuditLogEvent.class.getName())
                .payload(objectMapper.writeValueAsString(audit))
                .status(OutboxStatus.PENDING)
                .retryCount(0)
                .maxRetries(2)
                .build());

        processor.processOutboxForTenant();

        OutboxEvent stored = outboxRepository.findById(event.getId()).orElseThrow();
        assertEquals(OutboxStatus.PROCESSED, stored.getStatus());
        assertNotNull(stored.getProcessedAt());

        List<OutboxDelivery> deliveries =
                deliveryRepository.findByOutboxEventIdOrderByIdAsc(event.getId());
        assertEquals(1, deliveries.size());
        assertEquals("audit", deliveries.get(0).getConsumer());
        assertEquals(OutboxDeliveryStatus.DELIVERED, deliveries.get(0).getStatus());
        assertTrue(deliveries.get(0).getAttempts() == 0);

        List<AuditLog> auditLogs = auditLogRepository.findAll().stream()
                .filter(log -> "outbox integration audit".equals(log.getDescription()))
                .toList();
        assertEquals(1, auditLogs.size());
    }
}

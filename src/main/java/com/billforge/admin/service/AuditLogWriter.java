package com.billforge.admin.service;

import com.billforge.admin.entity.AuditLog;
import com.billforge.admin.repository.AuditLogRepository;
import com.billforge.shared.event.audit.AuditLogEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists an audit event. Kept separate from the event listener so the
 * transactional-outbox consumer can call it synchronously and propagate a
 * failure instead of swallowing it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuditLogWriter {

    private final AuditLogRepository auditLogRepository;

    /**
     * Joins the caller transaction when one exists. In the outbox path the
     * audit row and the outbox delivery acknowledgement therefore commit or
     * roll back together.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public AuditLog write(AuditLogEvent event) {
        AuditLog auditLog = AuditLog.builder()
                .whoUserId(event.getWhoUserId())
                .whoUserEmail(event.getWhoUserEmail())
                .whoUserName(event.getWhoUserName())
                .whoRole(event.getWhoRole())
                .whatAction(event.getAction())
                .whereEntityType(event.getEntityType())
                .whereEntityId(event.getEntityId())
                .whereEntityName(event.getEntityName())
                .changesBefore(event.getChangesBefore())
                .changesAfter(event.getChangesAfter())
                .changesSummary(event.getChangesSummary())
                .contextTenantId(event.getContextTenantId())
                .contextTenantName(event.getContextTenantName())
                .contextIpAddress(event.getContextIpAddress())
                .contextUserAgent(event.getContextUserAgent())
                .contextMetadata(event.getMetadata())
                .description(event.getDescription())
                .module(event.getModule())
                .severity(event.getSeverity() != null ? event.getSeverity() : "INFO")
                .build();

        AuditLog saved = auditLogRepository.save(auditLog);
        log.info("AUDIT_EVENT_SAVED action={} entityType={} entityId={} who={}",
                event.getAction(), event.getEntityType(), event.getEntityId(), event.getWhoUserEmail());
        return saved;
    }
}

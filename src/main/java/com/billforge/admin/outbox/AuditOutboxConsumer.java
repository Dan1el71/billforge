package com.billforge.admin.outbox;

import com.billforge.admin.service.AuditLogWriter;
import com.billforge.shared.event.DomainEvent;
import com.billforge.shared.event.audit.AuditLogEvent;
import com.billforge.shared.event.outbox.OutboxConsumer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Durable audit subscriber. Runs inside the outbox transaction: if the audit
 * row cannot be written, the delivery stays pending and is retried.
 */
@Component
@RequiredArgsConstructor
public class AuditOutboxConsumer implements OutboxConsumer {

    private final AuditLogWriter auditLogWriter;

    @Override
    public String name() {
        return "audit";
    }

    @Override
    public boolean supports(DomainEvent event) {
        return event instanceof AuditLogEvent;
    }

    @Override
    public void deliver(DomainEvent event) {
        auditLogWriter.write((AuditLogEvent) event);
    }
}

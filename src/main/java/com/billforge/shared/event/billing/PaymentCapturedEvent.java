package com.billforge.shared.event.billing;

import com.billforge.shared.enums.notification.NotificationEvent;
import com.billforge.shared.event.DomainEvent;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.*;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class PaymentCapturedEvent implements DomainEvent {
    private NotificationEvent eventType;
    private Long tenantId;
    private Long invoiceId;

    @Override
    public String getEventType() {
        return eventType != null ? eventType.name() : NotificationEvent.PAYMENT_CAPTURED.name();
    }
}

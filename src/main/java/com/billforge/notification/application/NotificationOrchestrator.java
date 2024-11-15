package com.billforge.notification.application;

import com.billforge.notification.domain.NotificationRequest;
import com.billforge.notification.template.TemplateRenderer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationOrchestrator {

    private final TemplateRenderer templateRenderer;
    private final ChannelRouter channelRouter;

    @Async
    public void process(NotificationRequest request) {
        try {
            deliverNow(request);
        } catch (Exception e) {
            log.error("Notification failed: template={}, recipient={}, error={}",
                    request.getTemplateName(), request.getRecipient(), e.getMessage(), e);
        }
    }

    /**
     * Synchronous delivery used by the transactional-outbox consumer.
     *
     * <p>Unlike {@link #process(NotificationRequest)} this method propagates
     * failures so the outbox delivery is not acknowledged when SMTP, template
     * rendering or the provider fails.</p>
     */
    public void deliverNow(NotificationRequest request) {
        log.debug("Delivering notification: channel={}, template={}, tenant={}",
                request.getChannel(), request.getTemplateName(), request.getTenantId());

        String rendered = templateRenderer.render(
                request.getTemplateName(), request.getVariables());
        channelRouter.route(request, rendered);

        log.debug("Notification sent successfully: template={}", request.getTemplateName());
    }
}

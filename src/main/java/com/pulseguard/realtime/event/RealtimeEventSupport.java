package com.pulseguard.realtime.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Publishes domain events to Spring's {@link ApplicationEventPublisher} only after the surrounding
 * database transaction commits, or immediately when no transaction synchronization is active.
 */
public final class RealtimeEventSupport {

    private static final Logger log = LoggerFactory.getLogger(RealtimeEventSupport.class);

    private RealtimeEventSupport() {
    }

    public static void publishAfterCommit(ApplicationEventPublisher publisher, Object event) {
        if (publisher == null || event == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publishSafely(publisher, event);
                }
            });
        } else {
            publishSafely(publisher, event);
        }
    }

    private static void publishSafely(ApplicationEventPublisher publisher, Object event) {
        try {
            publisher.publishEvent(event);
        } catch (Exception ex) {
            log.warn("Failed to publish real-time event {}: {}", event.getClass().getSimpleName(), ex.getMessage());
        }
    }
}

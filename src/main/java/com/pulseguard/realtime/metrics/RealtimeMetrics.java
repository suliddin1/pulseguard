package com.pulseguard.realtime.metrics;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Micrometer instrumentation for the real-time SSE event stream.
 * Uses only small fixed-vocabulary tags to prevent cardinality explosion.
 */
@Component
public class RealtimeMetrics {

    public static final String ACTIVE_SUBSCRIBERS_GAUGE = "pulseguard.realtime.subscribers.active";
    public static final String EVENTS_EMITTED_COUNTER = "pulseguard.realtime.events.emitted";
    public static final String EVENTS_DROPPED_COUNTER = "pulseguard.realtime.events.dropped";

    private final MeterRegistry meterRegistry;
    private final AtomicLong emittedTotal = new AtomicLong(0);
    private final AtomicLong droppedTotal = new AtomicLong(0);

    public RealtimeMetrics(@Autowired(required = false) MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void registerActiveSubscribersGauge(Supplier<Number> activeCountSupplier) {
        if (meterRegistry != null && activeCountSupplier != null) {
            Gauge.builder(ACTIVE_SUBSCRIBERS_GAUGE, activeCountSupplier)
                    .description("Current number of active SSE subscribers")
                    .register(meterRegistry);
        }
    }

    public void recordEmitted(String eventType) {
        emittedTotal.incrementAndGet();
        if (meterRegistry != null) {
            meterRegistry.counter(EVENTS_EMITTED_COUNTER, "type", eventType).increment();
        }
    }

    public void recordDropped(String reason) {
        droppedTotal.incrementAndGet();
        if (meterRegistry != null) {
            meterRegistry.counter(EVENTS_DROPPED_COUNTER, "reason", reason).increment();
        }
    }

    public long getEmittedTotal() {
        return emittedTotal.get();
    }

    public long getDroppedTotal() {
        return droppedTotal.get();
    }
}

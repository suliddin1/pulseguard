package com.pulseguard.realtime.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.incident.model.IncidentSeverity;
import com.pulseguard.incident.model.IncidentStatus;
import com.pulseguard.incident.model.IncidentType;
import com.pulseguard.realtime.config.RealtimeProperties;
import com.pulseguard.realtime.event.HealthCheckCompletedEvent;
import com.pulseguard.realtime.event.IncidentChangedEvent;
import com.pulseguard.realtime.event.IncidentEventAction;
import com.pulseguard.realtime.event.RealtimeEventSupport;
import com.pulseguard.realtime.metrics.RealtimeMetrics;
import com.pulseguard.service.model.ServiceStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SseEventStreamServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-26T18:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
    private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder()
            .findAndAddModules()
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    private final List<SseEventStreamService> servicesToCleanup = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (SseEventStreamService service : servicesToCleanup) {
            service.shutdown();
        }
        servicesToCleanup.clear();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("subscribe emits connected event immediately and updates subscriber gauge and counter")
    void subscribeEmitsConnectedEventAndUpdatesMetrics() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RealtimeMetrics metrics = new RealtimeMetrics(meterRegistry);

        List<RecordingSseEmitter> emitters = new ArrayList<>();
        SseEventStreamService service = createDirectService(properties, metrics, emitters, false);

        service.subscribe();

        assertThat(service.getActiveSubscriberCount()).isEqualTo(1);
        assertThat(meterRegistry.get(RealtimeMetrics.ACTIVE_SUBSCRIBERS_GAUGE).gauge().value()).isEqualTo(1.0);
        assertThat(meterRegistry.get(RealtimeMetrics.EVENTS_EMITTED_COUNTER).tag("type", "connected").counter().count())
                .isEqualTo(1.0);

        assertThat(emitters).hasSize(1);
        String payload = emitters.get(0).sentFrames.get(0);
        assertThat(payload).contains("event:connected");
        JsonNode json = extractDataJson(payload);
        assertThat(json.get("connectedAt").asText()).isEqualTo(FIXED_NOW.toString());
        assertThat(json.get("activeSubscribers").asInt()).isEqualTo(1);
    }

    @Test
    @DisplayName("subscribe enforces bounded subscriber cap even under concurrency")
    void subscribeEnforcesBoundedSubscriberCapConcurrently() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        properties.setMaxSubscribers(5);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RealtimeMetrics metrics = new RealtimeMetrics(meterRegistry);

        SseEventStreamService service = createDirectService(properties, metrics, Collections.synchronizedList(new ArrayList<>()), false);

        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threads);
        AtomicInteger accepted = new AtomicInteger(0);
        AtomicInteger rejected = new AtomicInteger(0);

        try {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    try {
                        startLatch.await();
                        service.subscribe();
                        accepted.incrementAndGet();
                    } catch (StreamCapacityExceededException ex) {
                        rejected.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } finally {
                        doneLatch.countDown();
                    }
                });
            }
            startLatch.countDown();
            assertThat(doneLatch.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        assertThat(accepted.get()).isEqualTo(5);
        assertThat(rejected.get()).isEqualTo(15);
        assertThat(service.getActiveSubscriberCount()).isEqualTo(5);
        assertThat(meterRegistry.get(RealtimeMetrics.EVENTS_DROPPED_COUNTER).tag("reason", "capacity_exceeded").counter().count())
                .isEqualTo(15.0);
    }

    @Test
    @DisplayName("broadcasts health_check, incident, and heartbeat events with exact locked JSON contracts")
    void broadcastsHealthCheckIncidentAndHeartbeatEvents() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RealtimeMetrics metrics = new RealtimeMetrics(meterRegistry);

        List<RecordingSseEmitter> emitters = new ArrayList<>();
        SseEventStreamService service = createDirectService(properties, metrics, emitters, false);

        service.subscribe();

        UUID serviceId = UUID.randomUUID();
        UUID incidentId = UUID.randomUUID();

        service.onHealthCheckCompleted(new HealthCheckCompletedEvent(
                serviceId,
                "Orders API",
                ServiceStatus.HEALTHY,
                HealthCheckResult.SUCCESS,
                42L,
                200,
                FIXED_NOW
        ));

        service.onIncidentChanged(new IncidentChangedEvent(
                IncidentEventAction.OPENED,
                incidentId,
                serviceId,
                "Orders API",
                IncidentType.SERVICE_UNAVAILABLE,
                IncidentSeverity.CRITICAL,
                IncidentStatus.OPEN,
                "Service unavailable: 3 consecutive failures",
                3L,
                FIXED_NOW
        ));

        service.sendHeartbeat();

        List<String> frames = emitters.get(0).sentFrames;
        assertThat(frames).hasSize(4);

        // health_check frame
        assertThat(frames.get(1)).contains("event:health_check");
        JsonNode hcJson = extractDataJson(frames.get(1));
        assertThat(hcJson.get("serviceId").asText()).isEqualTo(serviceId.toString());
        assertThat(hcJson.get("serviceName").asText()).isEqualTo("Orders API");
        assertThat(hcJson.get("serviceStatus").asText()).isEqualTo("HEALTHY");
        assertThat(hcJson.get("result").asText()).isEqualTo("SUCCESS");
        assertThat(hcJson.get("responseTimeMs").asLong()).isEqualTo(42L);
        assertThat(hcJson.get("httpStatusCode").asInt()).isEqualTo(200);
        assertThat(hcJson.get("checkedAt").asText()).isEqualTo(FIXED_NOW.toString());

        // incident frame
        assertThat(frames.get(2)).contains("event:incident");
        JsonNode incJson = extractDataJson(frames.get(2));
        assertThat(incJson.get("action").asText()).isEqualTo("OPENED");
        assertThat(incJson.get("incidentId").asText()).isEqualTo(incidentId.toString());
        assertThat(incJson.get("serviceId").asText()).isEqualTo(serviceId.toString());
        assertThat(incJson.get("serviceName").asText()).isEqualTo("Orders API");
        assertThat(incJson.get("incidentType").asText()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(incJson.get("severity").asText()).isEqualTo("CRITICAL");
        assertThat(incJson.get("status").asText()).isEqualTo("OPEN");
        assertThat(incJson.get("summary").asText()).isEqualTo("Service unavailable: 3 consecutive failures");
        assertThat(incJson.get("occurrenceCount").asLong()).isEqualTo(3L);
        assertThat(incJson.get("occurredAt").asText()).isEqualTo(FIXED_NOW.toString());

        // heartbeat frame
        assertThat(frames.get(3)).contains("event:heartbeat");
        JsonNode hbJson = extractDataJson(frames.get(3));
        assertThat(hbJson.get("timestamp").asText()).isEqualTo(FIXED_NOW.toString());
    }

    @Test
    @DisplayName("removes disconnected/errored emitter immediately without affecting healthy subscribers")
    void removesErroredEmitterImmediately() {
        RealtimeProperties properties = new RealtimeProperties();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RealtimeMetrics metrics = new RealtimeMetrics(meterRegistry);

        List<RecordingSseEmitter> emitters = new ArrayList<>();
        SseEventStreamService service = createDirectService(properties, metrics, emitters, false);

        service.subscribe();
        service.subscribe();
        assertThat(service.getActiveSubscriberCount()).isEqualTo(2);

        // First subscriber fails on next send
        emitters.get(0).failNextSend = true;

        service.onHealthCheckCompleted(new HealthCheckCompletedEvent(
                UUID.randomUUID(),
                "Payments API",
                ServiceStatus.UNHEALTHY,
                HealthCheckResult.TIMEOUT,
                5000L,
                null,
                FIXED_NOW
        ));

        assertThat(service.getActiveSubscriberCount()).isEqualTo(1);
        assertThat(emitters.get(0).completed).isTrue();
        assertThat(emitters.get(1).sentFrames).hasSize(2); // connected + health_check
        assertThat(meterRegistry.get(RealtimeMetrics.EVENTS_DROPPED_COUNTER).tag("reason", "send_failed").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    @DisplayName("drops events without blocking caller thread when broadcaster queue is saturated")
    void dropsEventsWithoutBlockingWhenQueueFull() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        properties.setEventQueueCapacity(1);
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RealtimeMetrics metrics = new RealtimeMetrics(meterRegistry);

        CountDownLatch blockWorker = new CountDownLatch(1);
        CountDownLatch workerEntered = new CountDownLatch(1);

        ExecutorService tinyBoundedExecutor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1),
                new ThreadPoolExecutor.AbortPolicy()
        );

        SseEventStreamService service = new SseEventStreamService(
                properties, OBJECT_MAPPER, metrics, FIXED_CLOCK, tinyBoundedExecutor, true
        ) {
            @Override
            protected SseEmitter createEmitter(long timeoutMs) {
                return new RecordingSseEmitter(timeoutMs) {
                    private boolean firstSent = false;

                    @Override
                    public void send(SseEventBuilder builder) throws IOException {
                        if (firstSent) {
                            workerEntered.countDown();
                            try {
                                blockWorker.await(3, TimeUnit.SECONDS);
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                        } else {
                            firstSent = true;
                        }
                        super.send(builder);
                    }
                };
            }
        };
        servicesToCleanup.add(service);

        service.subscribe();

        HealthCheckCompletedEvent event = new HealthCheckCompletedEvent(
                UUID.randomUUID(), "Slow Consumer Test", ServiceStatus.HEALTHY,
                HealthCheckResult.SUCCESS, 10L, 200, FIXED_NOW
        );

        // Task 1 occupies the single worker thread
        service.onHealthCheckCompleted(event);
        assertThat(workerEntered.await(2, TimeUnit.SECONDS)).isTrue();

        // Task 2 fills the queue (capacity = 1)
        service.onHealthCheckCompleted(event);

        // Task 3 must NOT block and must be dropped with reason=queue_full
        long startNanos = System.nanoTime();
        service.onHealthCheckCompleted(event);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        assertThat(elapsedMs).isLessThan(500L);
        assertThat(meterRegistry.get(RealtimeMetrics.EVENTS_DROPPED_COUNTER).tag("reason", "queue_full").counter().count())
                .isEqualTo(1.0);

        blockWorker.countDown();
    }

    @Test
    @DisplayName("shutdown completes all active emitters and rejects subsequent subscriptions")
    void shutdownClosesAllEmittersAndRejectsNewSubscriptions() {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeMetrics metrics = new RealtimeMetrics(new SimpleMeterRegistry());
        List<RecordingSseEmitter> emitters = new ArrayList<>();

        SseEventStreamService service = createDirectService(properties, metrics, emitters, false);
        service.subscribe();
        service.subscribe();
        assertThat(service.getActiveSubscriberCount()).isEqualTo(2);

        service.onContextClosed();
        // Idempotent second call via @PreDestroy must be safe
        service.shutdown();

        assertThat(service.isShuttingDown()).isTrue();
        assertThat(service.getActiveSubscriberCount()).isEqualTo(0);
        assertThat(emitters).allMatch(e -> e.completed);
        assertThatThrownBy(service::subscribe)
                .isInstanceOf(StreamCapacityExceededException.class)
                .hasMessageContaining("shutting down");
    }

    @Test
    @DisplayName("RealtimeEventSupport publishes immediately without tx and defers until commit when tx active")
    void realtimeEventSupportHonorsTransactionSynchronization() {
        List<Object> published = new ArrayList<>();
        ApplicationEventPublisher publisher = published::add;

        // Without active tx -> immediate
        RealtimeEventSupport.publishAfterCommit(publisher, "immediate-event");
        assertThat(published).containsExactly("immediate-event");

        // With active tx -> deferred until commit
        TransactionSynchronizationManager.initSynchronization();
        RealtimeEventSupport.publishAfterCommit(publisher, "committed-event");
        assertThat(published).containsExactly("immediate-event");

        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        TransactionSynchronizationManager.clearSynchronization();
        assertThat(published).containsExactly("immediate-event", "committed-event");

        // With active tx rolled back -> never published
        TransactionSynchronizationManager.initSynchronization();
        RealtimeEventSupport.publishAfterCommit(publisher, "rolled-back-event");
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        }
        TransactionSynchronizationManager.clearSynchronization();
        assertThat(published).containsExactly("immediate-event", "committed-event");
    }

    private SseEventStreamService createDirectService(
            RealtimeProperties properties,
            RealtimeMetrics metrics,
            List<RecordingSseEmitter> emitterSink,
            boolean ownsExecutor
    ) {
        ExecutorService directExecutor = new DirectExecutorService();
        SseEventStreamService service = new SseEventStreamService(
                properties, OBJECT_MAPPER, metrics, FIXED_CLOCK, directExecutor, ownsExecutor
        ) {
            @Override
            protected SseEmitter createEmitter(long timeoutMs) {
                RecordingSseEmitter emitter = new RecordingSseEmitter(timeoutMs);
                emitterSink.add(emitter);
                return emitter;
            }
        };
        servicesToCleanup.add(service);
        return service;
    }

    private JsonNode extractDataJson(String frame) throws Exception {
        for (String line : frame.split("\n")) {
            if (line.startsWith("data:")) {
                return OBJECT_MAPPER.readTree(line.substring("data:".length()).trim());
            }
        }
        throw new AssertionError("No data: line found in SSE frame: " + frame);
    }

    private static class RecordingSseEmitter extends SseEmitter {
        final List<String> sentFrames = Collections.synchronizedList(new ArrayList<>());
        volatile boolean failNextSend = false;
        volatile boolean completed = false;

        RecordingSseEmitter(Long timeout) {
            super(timeout);
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            if (failNextSend) {
                throw new IOException("Simulated client disconnect");
            }
            Set<ResponseBodyEmitter.DataWithMediaType> parts = builder.build();
            StringBuilder sb = new StringBuilder();
            for (ResponseBodyEmitter.DataWithMediaType part : parts) {
                sb.append(part.getData());
            }
            sentFrames.add(sb.toString());
        }

        @Override
        public synchronized void complete() {
            this.completed = true;
            super.complete();
        }
    }

    private static final class DirectExecutorService extends java.util.concurrent.AbstractExecutorService {
        private volatile boolean shutdown = false;

        @Override
        public void shutdown() {
            shutdown = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown = true;
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean isTerminated() {
            return shutdown;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }

        @Override
        public void execute(Runnable command) {
            command.run();
        }
    }
}

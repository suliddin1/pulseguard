package com.pulseguard.realtime.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.pulseguard.realtime.config.RealtimeProperties;
import com.pulseguard.realtime.event.ConnectedEvent;
import com.pulseguard.realtime.event.HealthCheckCompletedEvent;
import com.pulseguard.realtime.event.HeartbeatEvent;
import com.pulseguard.realtime.event.IncidentChangedEvent;
import com.pulseguard.realtime.metrics.RealtimeMetrics;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages bounded Server-Sent Events (SSE) subscriptions and non-blocking event fan-out.
 *
 * <p>All post-connect writes execute on a single bounded background executor so slow or disconnected
 * HTTP clients never block health-check or incident evaluation threads.
 */
@Service
public class SseEventStreamService {

    public static final String EVENT_CONNECTED = "connected";
    public static final String EVENT_HEALTH_CHECK = "health_check";
    public static final String EVENT_INCIDENT = "incident";
    public static final String EVENT_HEARTBEAT = "heartbeat";

    private static final Logger log = LoggerFactory.getLogger(SseEventStreamService.class);

    private final RealtimeProperties properties;
    private final ObjectMapper objectMapper;
    private final RealtimeMetrics metrics;
    private final Clock clock;
    private final ExecutorService broadcasterExecutor;
    private final boolean ownsExecutor;

    private final Set<SubscriberSession> subscribers = ConcurrentHashMap.newKeySet();
    private final AtomicInteger activeSubscribers = new AtomicInteger(0);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

    @Autowired
    public SseEventStreamService(
            RealtimeProperties properties,
            @Autowired(required = false) ObjectMapper objectMapper,
            RealtimeMetrics metrics,
            @Autowired(required = false) Clock clock
    ) {
        this(properties, objectMapper, metrics, clock, createDefaultExecutor(properties), true);
    }

    SseEventStreamService(
            RealtimeProperties properties,
            ObjectMapper objectMapper,
            RealtimeMetrics metrics,
            Clock clock,
            ExecutorService broadcasterExecutor,
            boolean ownsExecutor
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper != null ? objectMapper : defaultObjectMapper();
        this.metrics = metrics;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.broadcasterExecutor = broadcasterExecutor;
        this.ownsExecutor = ownsExecutor;
        this.metrics.registerActiveSubscribersGauge(activeSubscribers::get);
    }

    private static ObjectMapper defaultObjectMapper() {
        return JsonMapper.builder()
                .findAndAddModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .build();
    }

    private static ExecutorService createDefaultExecutor(RealtimeProperties properties) {
        int capacity = Math.max(16, properties.getEventQueueCapacity());
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "pg-sse-broadcaster");
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(capacity),
                threadFactory,
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    /**
     * Registers a new SSE subscriber if capacity allows, immediately emitting the {@code connected} event.
     *
     * @throws StreamCapacityExceededException when subscriber cap is reached or service is shutting down
     */
    public SseEmitter subscribe() {
        if (shuttingDown.get()) {
            metrics.recordDropped("shutting_down");
            throw new StreamCapacityExceededException("Real-time event stream is shutting down");
        }

        if (!tryReserveSlot()) {
            metrics.recordDropped("capacity_exceeded");
            log.warn("Rejected SSE subscription: max subscribers ({}) reached", properties.getMaxSubscribers());
            throw new StreamCapacityExceededException(
                    "Maximum number of real-time stream subscribers (" + properties.getMaxSubscribers() + ") reached"
            );
        }

        SseEmitter emitter = createEmitter(properties.getEmitterTimeoutMs());
        SubscriberSession session = new SubscriberSession(emitter);

        emitter.onCompletion(() -> removeSubscriber(session));
        emitter.onTimeout(() -> {
            removeSubscriber(session);
            session.completeQuietly();
        });
        emitter.onError(ex -> removeSubscriber(session));

        ConnectedEvent connectedEvent = new ConnectedEvent(clock.instant(), activeSubscribers.get());
        try {
            String json = serialize(connectedEvent);
            session.send(EVENT_CONNECTED, json);
            metrics.recordEmitted(EVENT_CONNECTED);
        } catch (Exception ex) {
            metrics.recordDropped("send_failed");
            removeSubscriber(session);
            session.completeWithErrorQuietly(ex);
            log.debug("Failed to send initial connected event to SSE subscriber: {}", ex.getMessage());
            return emitter;
        }

        subscribers.add(session);

        // Close race window if shutdown began between tryReserveSlot and subscribers.add
        if (shuttingDown.get()) {
            removeSubscriber(session);
            session.completeQuietly();
            throw new StreamCapacityExceededException("Real-time event stream is shutting down");
        }

        log.debug("SSE subscriber connected (active subscribers: {})", activeSubscribers.get());
        return emitter;
    }

    /** Hook for tests to provide instrumented {@link SseEmitter} instances. */
    protected SseEmitter createEmitter(long timeoutMs) {
        return new SseEmitter(timeoutMs);
    }

    @EventListener
    public void onHealthCheckCompleted(HealthCheckCompletedEvent event) {
        if (event == null) {
            return;
        }
        enqueueBroadcast(EVENT_HEALTH_CHECK, event);
    }

    @EventListener
    public void onIncidentChanged(IncidentChangedEvent event) {
        if (event == null) {
            return;
        }
        enqueueBroadcast(EVENT_INCIDENT, event);
    }

    @Scheduled(
            fixedDelayString = "${pulseguard.realtime.heartbeat-interval-ms:25000}",
            initialDelayString = "${pulseguard.realtime.heartbeat-interval-ms:25000}"
    )
    public void sendHeartbeat() {
        if (shuttingDown.get() || activeSubscribers.get() == 0) {
            return;
        }
        enqueueBroadcast(EVENT_HEARTBEAT, new HeartbeatEvent(clock.instant()));
    }

    private void enqueueBroadcast(String eventName, Object payload) {
        if (shuttingDown.get() || activeSubscribers.get() == 0) {
            return;
        }

        final String json;
        try {
            json = serialize(payload);
        } catch (JsonProcessingException ex) {
            metrics.recordDropped("serialization_error");
            log.warn("Failed to serialize SSE event '{}': {}", eventName, ex.getMessage());
            return;
        }

        try {
            broadcasterExecutor.execute(() -> deliverToSubscribers(eventName, json));
        } catch (RejectedExecutionException ex) {
            metrics.recordDropped("queue_full");
            log.warn("Dropped SSE '{}' event because broadcaster queue is full", eventName);
        }
    }

    private void deliverToSubscribers(String eventName, String json) {
        if (shuttingDown.get()) {
            return;
        }
        for (SubscriberSession session : subscribers) {
            if (session.isClosed()) {
                continue;
            }
            try {
                session.send(eventName, json);
                metrics.recordEmitted(eventName);
            } catch (Exception ex) {
                metrics.recordDropped("send_failed");
                log.debug("Removing disconnected SSE subscriber after '{}' send failure: {}", eventName, ex.getMessage());
                removeSubscriber(session);
                session.completeQuietly();
            }
        }
    }

    private boolean tryReserveSlot() {
        int max = Math.max(1, properties.getMaxSubscribers());
        while (true) {
            int current = activeSubscribers.get();
            if (current >= max) {
                return false;
            }
            if (activeSubscribers.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private void removeSubscriber(SubscriberSession session) {
        if (session.markClosed()) {
            subscribers.remove(session);
            activeSubscribers.decrementAndGet();
            log.debug("SSE subscriber removed (active subscribers: {})", activeSubscribers.get());
        }
    }

    private String serialize(Object payload) throws JsonProcessingException {
        return objectMapper.writeValueAsString(payload);
    }

    public int getActiveSubscriberCount() {
        return activeSubscribers.get();
    }

    public boolean isShuttingDown() {
        return shuttingDown.get();
    }

    @EventListener(ContextClosedEvent.class)
    public void onContextClosed() {
        shutdown();
    }

    @PreDestroy
    public void shutdown() {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        log.info("Shutting down SSE event stream service ({} active subscribers)", activeSubscribers.get());
        if (ownsExecutor) {
            broadcasterExecutor.shutdownNow();
            try {
                broadcasterExecutor.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        for (SubscriberSession session : List.copyOf(subscribers)) {
            removeSubscriber(session);
            session.completeQuietly();
        }
    }

    private static final class SubscriberSession {
        private final SseEmitter emitter;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private SubscriberSession(SseEmitter emitter) {
            this.emitter = emitter;
        }

        boolean isClosed() {
            return closed.get();
        }

        boolean markClosed() {
            return closed.compareAndSet(false, true);
        }

        synchronized void send(String eventName, String json) throws IOException {
            if (closed.get()) {
                return;
            }
            emitter.send(SseEmitter.event()
                    .name(eventName)
                    .data(json));
        }

        void completeQuietly() {
            try {
                emitter.complete();
            } catch (Exception ignored) {
                // Best effort cleanup for already closed/errored emitters
            }
        }

        void completeWithErrorQuietly(Throwable ex) {
            try {
                emitter.completeWithError(ex);
            } catch (Exception ignored) {
                // Best effort cleanup
            }
        }
    }
}

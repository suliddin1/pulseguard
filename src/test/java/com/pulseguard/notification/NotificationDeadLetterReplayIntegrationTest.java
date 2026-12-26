package com.pulseguard.notification;

import com.pulseguard.common.exception.ErrorResponse;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.healthcheck.prober.HttpHealthProber;
import com.pulseguard.healthcheck.prober.ProbeResult;
import com.pulseguard.healthcheck.service.HealthCheckExecutionService;
import com.pulseguard.notification.config.NotificationProperties;
import com.pulseguard.notification.dispatcher.NotificationDispatcher;
import com.pulseguard.notification.dto.NotificationResponse;
import com.pulseguard.notification.model.NotificationChannelType;
import com.pulseguard.notification.model.NotificationEventType;
import com.pulseguard.notification.model.NotificationOutbox;
import com.pulseguard.notification.model.OutboxStatus;
import com.pulseguard.notification.repository.NotificationAttemptRepository;
import com.pulseguard.notification.repository.NotificationOutboxRepository;
import com.pulseguard.service.dto.CreateServiceRequest;
import com.pulseguard.service.dto.ServiceResponse;
import com.pulseguard.service.service.ServiceManagementService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class NotificationDeadLetterReplayIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ServiceManagementService serviceManagementService;

    @Autowired
    private HealthCheckExecutionService healthCheckExecutionService;

    @Autowired
    private NotificationOutboxRepository outboxRepository;

    @Autowired
    private NotificationAttemptRepository attemptRepository;

    @Autowired
    private NotificationDispatcher notificationDispatcher;

    @Autowired
    private NotificationProperties properties;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockBean
    private HttpHealthProber httpHealthProber;

    private HttpServer mockReceiver;
    private final AtomicInteger receiverStatus = new AtomicInteger(400);
    private final AtomicInteger receivedCount = new AtomicInteger(0);

    @BeforeEach
    void setUp() throws IOException {
        attemptRepository.deleteAll();
        outboxRepository.deleteAll();
        receiverStatus.set(400);
        receivedCount.set(0);

        mockReceiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = mockReceiver.getAddress().getPort();
        mockReceiver.createContext("/webhook", exchange -> {
            receivedCount.incrementAndGet();
            exchange.sendResponseHeaders(receiverStatus.get(), -1);
            exchange.close();
        });
        mockReceiver.start();

        properties.getWebhook().setEnabled(true);
        properties.getWebhook().setUrl("http://127.0.0.1:" + port + "/webhook");
        properties.getWebhook().setSecret("replay-test-secret");
        properties.getSecurity().setAllowUnsafeDestinations(true);
    }

    @AfterEach
    void tearDown() {
        if (mockReceiver != null) {
            mockReceiver.stop(0);
        }
        properties.getWebhook().setEnabled(false);
    }

    @Test
    @DisplayName("Dead-letter outbox replay resets DEAD notification to PENDING, rejects non-DEAD with 409, and succeeds on redelivery")
    void deadLetterReplayEndToEnd() throws Exception {
        // 1. Trigger incident so an outbox row is enqueued
        ServiceResponse service = serviceManagementService.createService(new CreateServiceRequest(
                "Replay Service " + UUID.randomUUID().toString().substring(0, 6),
                "Dead-letter replay integration test",
                "https://replay.example.com/health",
                30,
                3000
        ));

        when(httpHealthProber.probe(anyString(), anyInt()))
                .thenReturn(ProbeResult.failure(150L, 503, "Service Unavailable"));

        healthCheckExecutionService.executeHealthCheck(service.id());
        healthCheckExecutionService.executeHealthCheck(service.id());
        healthCheckExecutionService.executeHealthCheck(service.id());

        NotificationOutbox created = outboxRepository.findAll().get(0);
        UUID outboxId = created.getId();

        // 2. Dispatch against 400 Bad Request -> permanent failure -> DEAD with 1 attempt recorded
        notificationDispatcher.dispatchBatch();
        waitForStatus(outboxId, OutboxStatus.DEAD, 5000);

        NotificationOutbox deadRow = outboxRepository.findById(outboxId).orElseThrow();
        assertThat(deadRow.getStatus()).isEqualTo(OutboxStatus.DEAD);
        assertThat(deadRow.getAttemptCount()).isEqualTo(1);
        assertThat(deadRow.getLastError()).isNotBlank();
        assertThat(attemptRepository.countByOutboxId(outboxId)).isEqualTo(1L);

        // 3. Replay via POST /api/v1/notifications/{id}/retry -> 200 OK
        Instant beforeReplay = Instant.now().minusSeconds(1);
        ResponseEntity<NotificationResponse> replayResp = restTemplate.postForEntity(
                "/api/v1/notifications/" + outboxId + "/retry",
                null,
                NotificationResponse.class
        );
        assertThat(replayResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replayResp.getBody()).isNotNull();
        assertThat(replayResp.getBody().id()).isEqualTo(outboxId);
        assertThat(replayResp.getBody().status()).isEqualTo(OutboxStatus.PENDING);
        assertThat(replayResp.getBody().attemptCount()).isZero();
        assertThat(replayResp.getBody().lastError()).isNull();
        assertThat(replayResp.getBody().nextAttemptAt()).isAfterOrEqualTo(beforeReplay);
        assertThat(replayResp.getBody().updatedAt()).isAfterOrEqualTo(beforeReplay);

        NotificationOutbox resetRow = outboxRepository.findById(outboxId).orElseThrow();
        assertThat(resetRow.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(resetRow.getAttemptCount()).isZero();
        assertThat(resetRow.getLeaseToken()).isNull();
        assertThat(resetRow.getLeaseExpiresAt()).isNull();
        assertThat(resetRow.getLastError()).isNull();

        // 4. Retrying again while PENDING -> 409 Conflict
        ResponseEntity<ErrorResponse> conflictPending = restTemplate.postForEntity(
                "/api/v1/notifications/" + outboxId + "/retry",
                null,
                ErrorResponse.class
        );
        assertThat(conflictPending.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflictPending.getBody()).isNotNull();
        assertThat(conflictPending.getBody().status()).isEqualTo(409);

        // 5. Fix webhook receiver to 200 OK and re-dispatch -> cleanly transitions to DELIVERED
        receiverStatus.set(200);
        int dispatched = notificationDispatcher.dispatchBatch();
        assertThat(dispatched).isEqualTo(1);
        waitForStatus(outboxId, OutboxStatus.DELIVERED, 5000);

        NotificationOutbox deliveredRow = outboxRepository.findById(outboxId).orElseThrow();
        assertThat(deliveredRow.getStatus()).isEqualTo(OutboxStatus.DELIVERED);
        assertThat(deliveredRow.getAttemptCount()).isEqualTo(1);
        assertThat(deliveredRow.getLastHttpStatus()).isEqualTo(200);
        assertThat(receivedCount.get()).isEqualTo(2);

        // 6. Retrying DELIVERED row -> 409 Conflict
        ResponseEntity<ErrorResponse> conflictDelivered = restTemplate.postForEntity(
                "/api/v1/notifications/" + outboxId + "/retry",
                null,
                ErrorResponse.class
        );
        assertThat(conflictDelivered.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    @DisplayName("Replay returns 404 for unknown ID and 409 for PROCESSING row")
    void replayNotFoundAndProcessingConflict() {
        // 404 Not Found
        UUID unknownId = UUID.randomUUID();
        ResponseEntity<ErrorResponse> notFoundResp = restTemplate.postForEntity(
                "/api/v1/notifications/" + unknownId + "/retry",
                null,
                ErrorResponse.class
        );
        assertThat(notFoundResp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(notFoundResp.getBody()).isNotNull();
        assertThat(notFoundResp.getBody().status()).isEqualTo(404);

        // 409 Conflict for PROCESSING row
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        NotificationOutbox processing = outboxRepository.save(new NotificationOutbox(
                UUID.randomUUID(),
                NotificationChannelType.WEBHOOK,
                NotificationEventType.INCIDENT_OPENED,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "{\"event\":\"processing\"}",
                now
        ));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            int claimed = outboxRepository.claim(
                    processing.getId(), "lease-1", now.plusSeconds(120), now,
                    OutboxStatus.PENDING, OutboxStatus.PROCESSING
            );
            assertThat(claimed).isEqualTo(1);
        });

        ResponseEntity<ErrorResponse> conflictProcessing = restTemplate.postForEntity(
                "/api/v1/notifications/" + processing.getId() + "/retry",
                null,
                ErrorResponse.class
        );
        assertThat(conflictProcessing.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflictProcessing.getBody()).isNotNull();
        assertThat(conflictProcessing.getBody().status()).isEqualTo(409);
    }

    private void waitForStatus(UUID outboxId, OutboxStatus expected, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            OutboxStatus current = outboxRepository.findById(outboxId).map(NotificationOutbox::getStatus).orElse(null);
            if (current == expected) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Timed out waiting for outbox " + outboxId + " to reach status " + expected);
    }
}

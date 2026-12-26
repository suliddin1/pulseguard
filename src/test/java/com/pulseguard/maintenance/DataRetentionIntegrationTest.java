package com.pulseguard.maintenance;

import com.pulseguard.healthcheck.model.HealthCheck;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.healthcheck.repository.HealthCheckRepository;
import com.pulseguard.maintenance.config.RetentionProperties;
import com.pulseguard.maintenance.service.DataRetentionService;
import com.pulseguard.maintenance.service.RetentionPurgeResult;
import com.pulseguard.notification.model.AttemptOutcome;
import com.pulseguard.notification.model.NotificationAttempt;
import com.pulseguard.notification.model.NotificationChannelType;
import com.pulseguard.notification.model.NotificationEventType;
import com.pulseguard.notification.model.NotificationOutbox;
import com.pulseguard.notification.model.OutboxStatus;
import com.pulseguard.notification.repository.NotificationAttemptRepository;
import com.pulseguard.notification.repository.NotificationOutboxRepository;
import com.pulseguard.service.model.MonitoredService;
import com.pulseguard.service.repository.ServiceRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class DataRetentionIntegrationTest {

    @Autowired
    private DataRetentionService dataRetentionService;

    @Autowired
    private RetentionProperties retentionProperties;

    @Autowired
    private ServiceRepository serviceRepository;

    @Autowired
    private HealthCheckRepository healthCheckRepository;

    @Autowired
    private NotificationOutboxRepository outboxRepository;

    @Autowired
    private NotificationAttemptRepository attemptRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private MeterRegistry meterRegistry;

    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void setUp() {
        transactionTemplate = new TransactionTemplate(transactionManager);
        attemptRepository.deleteAll();
        outboxRepository.deleteAll();
        healthCheckRepository.deleteAll();
        serviceRepository.deleteAll();

        retentionProperties.setHealthCheckRetentionDays(30);
        retentionProperties.setDeliveredOutboxRetentionDays(14);
        retentionProperties.setBatchSize(2); // Force multiple bounded batches
        retentionProperties.setMaxBatchesPerRun(100);
    }

    @Test
    @DisplayName("Purges expired health_checks and DELIVERED outbox rows (cascading attempts) while preserving recent and non-DELIVERED rows")
    void purgesOnlyExpiredHealthChecksAndDeliveredOutboxRows() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        MonitoredService service = serviceRepository.save(new MonitoredService(
                "Retention Test Service",
                "Test",
                "https://retention.example.com/health",
                60,
                3000
        ));

        // 5 expired health checks (> 30 days) -> requires 3 batches with batchSize=2
        for (int i = 0; i < 5; i++) {
            healthCheckRepository.save(new HealthCheck(
                    service,
                    now.minus(Duration.ofDays(31 + i)),
                    50L,
                    200,
                    HealthCheckResult.SUCCESS,
                    null
            ));
        }

        // 2 recent health checks (< 30 days) -> must be preserved
        HealthCheck recentCheck1 = healthCheckRepository.save(new HealthCheck(
                service, now.minus(Duration.ofDays(5)), 40L, 200, HealthCheckResult.SUCCESS, null
        ));
        HealthCheck recentCheck2 = healthCheckRepository.save(new HealthCheck(
                service, now.minus(Duration.ofHours(2)), 45L, 200, HealthCheckResult.SUCCESS, null
        ));

        // 3 expired DELIVERED outbox rows (> 14 days), one with child delivery attempt
        UUID oldDelivered1 = createOutboxWithStatus(OutboxStatus.DELIVERED, now.minus(Duration.ofDays(20)));
        UUID oldDelivered2 = createOutboxWithStatus(OutboxStatus.DELIVERED, now.minus(Duration.ofDays(18)));
        UUID oldDelivered3 = createOutboxWithStatus(OutboxStatus.DELIVERED, now.minus(Duration.ofDays(15)));
        attemptRepository.save(new NotificationAttempt(
                oldDelivered1, 1, now.minus(Duration.ofDays(20)), 80L, AttemptOutcome.SUCCESS, 200, null
        ));

        // Recent DELIVERED row (< 14 days) -> must be preserved
        UUID recentDelivered = createOutboxWithStatus(OutboxStatus.DELIVERED, now.minus(Duration.ofDays(3)));

        // Old non-DELIVERED rows (> 14 days) -> DEAD, PENDING, PROCESSING must NEVER be purged
        UUID oldDead = createOutboxWithStatus(OutboxStatus.DEAD, now.minus(Duration.ofDays(40)));
        UUID oldPending = createOutboxWithStatus(OutboxStatus.PENDING, now.minus(Duration.ofDays(40)));
        UUID oldProcessing = createOutboxWithStatus(OutboxStatus.PROCESSING, now.minus(Duration.ofDays(40)));

        double beforeHealthCounter = meterRegistry.get(DataRetentionService.PURGED_METRIC_NAME)
                .tag("entity", DataRetentionService.ENTITY_HEALTH_CHECKS).counter().count();
        double beforeOutboxCounter = meterRegistry.get(DataRetentionService.PURGED_METRIC_NAME)
                .tag("entity", DataRetentionService.ENTITY_DELIVERED_OUTBOX).counter().count();

        RetentionPurgeResult result = dataRetentionService.purgeExpiredData();

        assertThat(result.healthChecksPurged()).isEqualTo(5L);
        assertThat(result.deliveredOutboxPurged()).isEqualTo(3L);

        // Verify health checks remaining
        assertThat(healthCheckRepository.findAll())
                .extracting(HealthCheck::getId)
                .containsExactlyInAnyOrder(recentCheck1.getId(), recentCheck2.getId());

        // Verify outbox rows remaining
        assertThat(outboxRepository.findById(oldDelivered1)).isEmpty();
        assertThat(outboxRepository.findById(oldDelivered2)).isEmpty();
        assertThat(outboxRepository.findById(oldDelivered3)).isEmpty();
        assertThat(attemptRepository.countByOutboxId(oldDelivered1)).isZero();

        assertThat(outboxRepository.findById(recentDelivered)).isPresent();
        assertThat(outboxRepository.findById(oldDead)).isPresent();
        assertThat(outboxRepository.findById(oldPending)).isPresent();
        assertThat(outboxRepository.findById(oldProcessing)).isPresent();

        // Verify Micrometer counters incremented
        double afterHealthCounter = meterRegistry.get(DataRetentionService.PURGED_METRIC_NAME)
                .tag("entity", DataRetentionService.ENTITY_HEALTH_CHECKS).counter().count();
        double afterOutboxCounter = meterRegistry.get(DataRetentionService.PURGED_METRIC_NAME)
                .tag("entity", DataRetentionService.ENTITY_DELIVERED_OUTBOX).counter().count();

        assertThat(afterHealthCounter - beforeHealthCounter).isEqualTo(5.0);
        assertThat(afterOutboxCounter - beforeOutboxCounter).isEqualTo(3.0);
    }

    private UUID createOutboxWithStatus(OutboxStatus targetStatus, Instant timestamp) {
        NotificationOutbox created = outboxRepository.save(new NotificationOutbox(
                UUID.randomUUID(),
                NotificationChannelType.WEBHOOK,
                NotificationEventType.INCIDENT_OPENED,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "{\"event\":\"test\"}",
                timestamp
        ));

        if (targetStatus == OutboxStatus.PENDING) {
            return created.getId();
        }

        transactionTemplate.executeWithoutResult(status -> {
            String token = UUID.randomUUID().toString();
            int claimed = outboxRepository.claim(
                    created.getId(), token, timestamp.plusSeconds(120), timestamp,
                    OutboxStatus.PENDING, OutboxStatus.PROCESSING
            );
            assertThat(claimed).isEqualTo(1);
            if (targetStatus == OutboxStatus.DELIVERED) {
                int completed = outboxRepository.completeDelivered(
                        created.getId(), token, timestamp, 200,
                        OutboxStatus.DELIVERED, OutboxStatus.PROCESSING
                );
                assertThat(completed).isEqualTo(1);
            } else if (targetStatus == OutboxStatus.DEAD) {
                int completed = outboxRepository.completeDead(
                        created.getId(), token, timestamp, "permanent_failure", 400,
                        OutboxStatus.DEAD, OutboxStatus.PROCESSING
                );
                assertThat(completed).isEqualTo(1);
            }
        });

        return created.getId();
    }
}

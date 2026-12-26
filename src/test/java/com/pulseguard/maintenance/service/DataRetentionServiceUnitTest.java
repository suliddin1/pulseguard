package com.pulseguard.maintenance.service;

import com.pulseguard.maintenance.config.RetentionProperties;
import com.pulseguard.maintenance.repository.RetentionPurgeRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DataRetentionServiceUnitTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    @Mock
    private RetentionPurgeRepository retentionPurgeRepository;

    private RetentionProperties properties;
    private SimpleMeterRegistry meterRegistry;
    private DataRetentionService retentionService;

    @BeforeEach
    void setUp() {
        properties = new RetentionProperties();
        meterRegistry = new SimpleMeterRegistry();
        retentionService = new DataRetentionService(
                retentionPurgeRepository,
                properties,
                null,
                Clock.fixed(NOW, ZoneOffset.UTC),
                meterRegistry
        );
    }

    @Test
    @DisplayName("RetentionProperties defaults match locked operational contract")
    void defaultPropertiesMatchContract() {
        RetentionProperties defaults = new RetentionProperties();
        assertThat(defaults.isEnabled()).isTrue();
        assertThat(defaults.getIntervalMs()).isEqualTo(3_600_000L);
        assertThat(defaults.getHealthCheckRetentionDays()).isEqualTo(30);
        assertThat(defaults.getDeliveredOutboxRetentionDays()).isEqualTo(14);
        assertThat(defaults.getBatchSize()).isEqualTo(500);
    }

    @Test
    @DisplayName("runScheduledPurge does nothing when retention is disabled")
    void scheduledPurgeNoOpWhenDisabled() {
        properties.setEnabled(false);

        retentionService.runScheduledPurge();

        verify(retentionPurgeRepository, never()).deleteHealthChecksBatch(any(), anyInt());
        verify(retentionPurgeRepository, never()).deleteDeliveredOutboxBatch(any(), anyInt());
    }

    @Test
    @DisplayName("purges health_checks and delivered outbox in bounded batches and records Micrometer counters")
    void purgesInBoundedBatchesAndRecordsCounters() {
        properties.setBatchSize(100);
        Instant expectedHealthCutoff = NOW.minus(Duration.ofDays(30));
        Instant expectedOutboxCutoff = NOW.minus(Duration.ofDays(14));

        when(retentionPurgeRepository.deleteHealthChecksBatch(expectedHealthCutoff, 100))
                .thenReturn(100, 100, 35);
        when(retentionPurgeRepository.deleteDeliveredOutboxBatch(expectedOutboxCutoff, 100))
                .thenReturn(100, 12);

        RetentionPurgeResult result = retentionService.purgeExpiredData();

        assertThat(result.healthChecksPurged()).isEqualTo(235L);
        assertThat(result.deliveredOutboxPurged()).isEqualTo(112L);
        assertThat(result.totalPurged()).isEqualTo(347L);

        verify(retentionPurgeRepository, times(3)).deleteHealthChecksBatch(expectedHealthCutoff, 100);
        verify(retentionPurgeRepository, times(2)).deleteDeliveredOutboxBatch(expectedOutboxCutoff, 100);

        assertThat(meterRegistry.get(DataRetentionService.PURGED_METRIC_NAME)
                .tag("entity", DataRetentionService.ENTITY_HEALTH_CHECKS).counter().count())
                .isEqualTo(235.0);
        assertThat(meterRegistry.get(DataRetentionService.PURGED_METRIC_NAME)
                .tag("entity", DataRetentionService.ENTITY_DELIVERED_OUTBOX).counter().count())
                .isEqualTo(112.0);
    }

    @Test
    @DisplayName("respects maxBatchesPerRun cap so a single scheduled tick remains bounded")
    void respectsMaxBatchesPerRunCap() {
        properties.setBatchSize(50);
        properties.setMaxBatchesPerRun(3);

        when(retentionPurgeRepository.deleteHealthChecksBatch(any(), eq(50))).thenReturn(50);
        when(retentionPurgeRepository.deleteDeliveredOutboxBatch(any(), eq(50))).thenReturn(0);

        RetentionPurgeResult result = retentionService.purgeExpiredData();

        assertThat(result.healthChecksPurged()).isEqualTo(150L);
        verify(retentionPurgeRepository, times(3)).deleteHealthChecksBatch(any(), eq(50));
    }

    @Test
    @DisplayName("catches database failure during health_checks purge without crashing scheduler or skipping outbox purge")
    void failureInOneEntityDoesNotCrashOrSkipOtherEntity() {
        properties.setBatchSize(50);

        when(retentionPurgeRepository.deleteHealthChecksBatch(any(), eq(50)))
                .thenThrow(new RuntimeException("Simulated DB timeout"));
        when(retentionPurgeRepository.deleteDeliveredOutboxBatch(any(), eq(50)))
                .thenReturn(15);

        RetentionPurgeResult result = retentionService.purgeExpiredData();

        assertThat(result.healthChecksPurged()).isEqualTo(0L);
        assertThat(result.deliveredOutboxPurged()).isEqualTo(15L);
        assertThat(meterRegistry.get(DataRetentionService.ERRORS_METRIC_NAME)
                .tag("entity", DataRetentionService.ENTITY_HEALTH_CHECKS).counter().count())
                .isEqualTo(1.0);
        assertThat(meterRegistry.get(DataRetentionService.PURGED_METRIC_NAME)
                .tag("entity", DataRetentionService.ENTITY_DELIVERED_OUTBOX).counter().count())
                .isEqualTo(15.0);
    }

    @Test
    @DisplayName("skips purge safely when retention days is non-positive")
    void skipsWhenRetentionDaysNonPositive() {
        properties.setHealthCheckRetentionDays(0);
        properties.setDeliveredOutboxRetentionDays(-5);

        RetentionPurgeResult result = retentionService.purgeExpiredData();

        assertThat(result.totalPurged()).isZero();
        verify(retentionPurgeRepository, never()).deleteHealthChecksBatch(any(), anyInt());
        verify(retentionPurgeRepository, never()).deleteDeliveredOutboxBatch(any(), anyInt());
    }
}

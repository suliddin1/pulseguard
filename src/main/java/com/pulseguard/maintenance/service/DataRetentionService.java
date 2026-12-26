package com.pulseguard.maintenance.service;

import com.pulseguard.maintenance.config.RetentionProperties;
import com.pulseguard.maintenance.repository.RetentionPurgeRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.IntSupplier;

/**
 * Periodic bounded retention housekeeping for historical {@code health_checks} and {@code DELIVERED}
 * {@code notification_outbox} rows.
 *
 * <p>Each batch runs in its own short transaction so table locks stay brief and failures in one entity
 * purge never crash the Spring scheduler or prevent cleanup of the other entity.
 */
@Service
public class DataRetentionService {

    public static final String PURGED_METRIC_NAME = "pulseguard.retention.purged.total";
    public static final String ERRORS_METRIC_NAME = "pulseguard.retention.errors.total";
    public static final String ENTITY_HEALTH_CHECKS = "health_checks";
    public static final String ENTITY_DELIVERED_OUTBOX = "notification_outbox";

    private static final Logger log = LoggerFactory.getLogger(DataRetentionService.class);

    private final RetentionPurgeRepository retentionPurgeRepository;
    private final RetentionProperties properties;
    private final TransactionOperations transactionOperations;
    private final Clock clock;
    private final MeterRegistry meterRegistry;
    private final Counter healthChecksPurgedCounter;
    private final Counter deliveredOutboxPurgedCounter;

    @Autowired
    public DataRetentionService(
            RetentionPurgeRepository retentionPurgeRepository,
            RetentionProperties properties,
            @Autowired(required = false) PlatformTransactionManager transactionManager,
            @Autowired(required = false) Clock clock,
            @Autowired(required = false) MeterRegistry meterRegistry
    ) {
        this.retentionPurgeRepository = retentionPurgeRepository;
        this.properties = properties;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.meterRegistry = meterRegistry;

        if (transactionManager != null) {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.transactionOperations = template;
        } else {
            this.transactionOperations = TransactionOperations.withoutTransaction();
        }

        if (meterRegistry != null) {
            this.healthChecksPurgedCounter = Counter.builder(PURGED_METRIC_NAME)
                    .description("Total rows purged by data retention housekeeping")
                    .tag("entity", ENTITY_HEALTH_CHECKS)
                    .register(meterRegistry);
            this.deliveredOutboxPurgedCounter = Counter.builder(PURGED_METRIC_NAME)
                    .description("Total rows purged by data retention housekeeping")
                    .tag("entity", ENTITY_DELIVERED_OUTBOX)
                    .register(meterRegistry);
        } else {
            this.healthChecksPurgedCounter = null;
            this.deliveredOutboxPurgedCounter = null;
        }
    }

    @Scheduled(
            fixedDelayString = "${pulseguard.retention.interval-ms:3600000}",
            initialDelayString = "${pulseguard.retention.initial-delay-ms:60000}"
    )
    public void runScheduledPurge() {
        if (!properties.isEnabled()) {
            log.trace("Data retention housekeeping is disabled via configuration");
            return;
        }
        purgeExpiredData();
    }

    /**
     * Executes bounded batch purges for both {@code health_checks} and {@code DELIVERED} outbox entries.
     * Failures are logged and counted without propagating exceptions.
     */
    public RetentionPurgeResult purgeExpiredData() {
        Instant now = clock.instant();
        int batchSize = Math.max(1, properties.getBatchSize());
        int maxBatches = Math.max(1, properties.getMaxBatchesPerRun());

        long healthChecksPurged = purgeHealthChecks(now, batchSize, maxBatches);
        long deliveredOutboxPurged = purgeDeliveredOutbox(now, batchSize, maxBatches);

        if (healthChecksPurged > 0 || deliveredOutboxPurged > 0) {
            log.info("Data retention purge completed: health_checks={}, delivered_outbox={}",
                    healthChecksPurged, deliveredOutboxPurged);
        } else {
            log.debug("Data retention purge completed: no expired rows found");
        }

        return new RetentionPurgeResult(healthChecksPurged, deliveredOutboxPurged);
    }

    private long purgeHealthChecks(Instant now, int batchSize, int maxBatches) {
        int retentionDays = properties.getHealthCheckRetentionDays();
        if (retentionDays <= 0) {
            log.warn("Skipping health_checks retention purge because healthCheckRetentionDays={} is non-positive", retentionDays);
            return 0;
        }

        Instant cutoff = now.minus(Duration.ofDays(retentionDays));
        return purgeInBatches(
                ENTITY_HEALTH_CHECKS,
                batchSize,
                maxBatches,
                () -> retentionPurgeRepository.deleteHealthChecksBatch(cutoff, batchSize),
                healthChecksPurgedCounter
        );
    }

    private long purgeDeliveredOutbox(Instant now, int batchSize, int maxBatches) {
        int retentionDays = properties.getDeliveredOutboxRetentionDays();
        if (retentionDays <= 0) {
            log.warn("Skipping notification_outbox retention purge because deliveredOutboxRetentionDays={} is non-positive", retentionDays);
            return 0;
        }

        Instant cutoff = now.minus(Duration.ofDays(retentionDays));
        return purgeInBatches(
                ENTITY_DELIVERED_OUTBOX,
                batchSize,
                maxBatches,
                () -> retentionPurgeRepository.deleteDeliveredOutboxBatch(cutoff, batchSize),
                deliveredOutboxPurgedCounter
        );
    }

    private long purgeInBatches(
            String entityTag,
            int batchSize,
            int maxBatches,
            IntSupplier batchAction,
            Counter purgedCounter
    ) {
        long totalDeleted = 0;
        try {
            for (int batch = 0; batch < maxBatches; batch++) {
                Integer deleted = transactionOperations.execute(status -> batchAction.getAsInt());
                int batchCount = deleted != null ? deleted : 0;
                if (batchCount <= 0) {
                    break;
                }
                totalDeleted += batchCount;
                if (purgedCounter != null) {
                    purgedCounter.increment(batchCount);
                }
                if (batchCount < batchSize) {
                    break;
                }
            }
        } catch (Exception ex) {
            if (meterRegistry != null) {
                meterRegistry.counter(ERRORS_METRIC_NAME, "entity", entityTag).increment();
            }
            log.error("Data retention purge failed for '{}' after deleting {} rows: {}",
                    entityTag, totalDeleted, ex.getMessage(), ex);
        }
        return totalDeleted;
    }
}

package com.pulseguard.maintenance.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "pulseguard.retention")
public class RetentionProperties {

    private boolean enabled = true;
    private long intervalMs = 3_600_000L;
    private long initialDelayMs = 60_000L;
    private int healthCheckRetentionDays = 30;
    private int deliveredOutboxRetentionDays = 14;
    private int batchSize = 500;
    private int maxBatchesPerRun = 100;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getIntervalMs() {
        return intervalMs;
    }

    public void setIntervalMs(long intervalMs) {
        this.intervalMs = Math.max(1_000L, intervalMs);
    }

    public long getInitialDelayMs() {
        return initialDelayMs;
    }

    public void setInitialDelayMs(long initialDelayMs) {
        this.initialDelayMs = Math.max(0L, initialDelayMs);
    }

    public int getHealthCheckRetentionDays() {
        return healthCheckRetentionDays;
    }

    public void setHealthCheckRetentionDays(int healthCheckRetentionDays) {
        this.healthCheckRetentionDays = healthCheckRetentionDays;
    }

    public int getDeliveredOutboxRetentionDays() {
        return deliveredOutboxRetentionDays;
    }

    public void setDeliveredOutboxRetentionDays(int deliveredOutboxRetentionDays) {
        this.deliveredOutboxRetentionDays = deliveredOutboxRetentionDays;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = Math.max(1, Math.min(batchSize, 5_000));
    }

    public int getMaxBatchesPerRun() {
        return maxBatchesPerRun;
    }

    public void setMaxBatchesPerRun(int maxBatchesPerRun) {
        this.maxBatchesPerRun = Math.max(1, maxBatchesPerRun);
    }
}

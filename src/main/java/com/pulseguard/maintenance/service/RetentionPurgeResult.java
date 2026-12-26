package com.pulseguard.maintenance.service;

public record RetentionPurgeResult(
        long healthChecksPurged,
        long deliveredOutboxPurged
) {
    public long totalPurged() {
        return healthChecksPurged + deliveredOutboxPurged;
    }
}

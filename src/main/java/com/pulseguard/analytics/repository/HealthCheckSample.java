package com.pulseguard.analytics.repository;

import com.pulseguard.healthcheck.model.HealthCheckResult;

import java.time.Instant;

public record HealthCheckSample(
        Instant checkedAt,
        HealthCheckResult result,
        long responseTimeMs
) {
}

package com.pulseguard.analytics.dto;

import com.pulseguard.service.model.ServiceStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ServiceAnalyticsResponse(
        UUID serviceId,
        String serviceName,
        ServiceStatus status,
        boolean enabled,
        Instant windowStart,
        Instant windowEnd,
        long totalChecks,
        long successChecks,
        long failureChecks,
        long timeoutChecks,
        Double uptimePercent,
        double errorRate,
        LatencyStats latency,
        IncidentStats incidents,
        List<TimeSeriesBucket> series
) {

    public record LatencyStats(
            Long minMs,
            Double avgMs,
            Double p50Ms,
            Double p95Ms,
            Double p99Ms,
            Long maxMs
    ) {
        public static LatencyStats empty() {
            return new LatencyStats(null, null, null, null, null, null);
        }
    }

    public record IncidentStats(
            long totalInWindow,
            long openCount,
            long resolvedInWindow,
            Double mttrSeconds,
            long totalDowntimeSeconds
    ) {
    }

    public record TimeSeriesBucket(
            Instant bucketStart,
            Instant bucketEnd,
            long totalChecks,
            long successChecks,
            Double uptimePercent,
            Double avgLatencyMs,
            Double p95LatencyMs
    ) {
    }
}

package com.pulseguard.analytics.dto;

import java.time.Instant;

public record FleetOverviewResponse(
        Instant generatedAt,
        ServicesSummary services,
        IncidentsSummary incidents,
        NotificationsSummary notifications,
        ChecksSummary checksLast24h
) {

    public record ServicesSummary(
            long total,
            long enabled,
            long disabled,
            long healthy,
            long degraded,
            long unhealthy,
            long unknown
    ) {
    }

    public record IncidentsSummary(
            long openTotal,
            long openCritical,
            long openWarning,
            long resolvedLast24h
    ) {
    }

    public record NotificationsSummary(
            long pending,
            long processing,
            long deliveredLast24h,
            long dead
    ) {
    }

    public record ChecksSummary(
            long total,
            long success,
            long failure,
            long timeout,
            Double globalUptimePercent
    ) {
    }
}

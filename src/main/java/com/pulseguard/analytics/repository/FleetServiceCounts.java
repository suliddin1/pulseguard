package com.pulseguard.analytics.repository;

public record FleetServiceCounts(
        long total,
        long enabled,
        long disabled,
        long healthy,
        long degraded,
        long unhealthy,
        long unknown
) {
}

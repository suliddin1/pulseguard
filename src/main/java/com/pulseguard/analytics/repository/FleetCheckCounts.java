package com.pulseguard.analytics.repository;

public record FleetCheckCounts(
        long total,
        long success,
        long failure,
        long timeout
) {
}

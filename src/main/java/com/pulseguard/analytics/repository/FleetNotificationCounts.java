package com.pulseguard.analytics.repository;

public record FleetNotificationCounts(
        long pending,
        long processing,
        long deliveredLast24h,
        long dead
) {
}

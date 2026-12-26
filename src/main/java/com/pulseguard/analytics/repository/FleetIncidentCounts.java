package com.pulseguard.analytics.repository;

public record FleetIncidentCounts(
        long openTotal,
        long openCritical,
        long openWarning,
        long resolvedLast24h
) {
}

package com.pulseguard.analytics.repository;

import com.pulseguard.incident.model.IncidentStatus;

import java.time.Instant;

public record IncidentInterval(
        IncidentStatus status,
        Instant startedAt,
        Instant resolvedAt
) {
}

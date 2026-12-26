package com.pulseguard.realtime.event;

import com.pulseguard.incident.model.Incident;
import com.pulseguard.incident.model.IncidentSeverity;
import com.pulseguard.incident.model.IncidentStatus;
import com.pulseguard.incident.model.IncidentType;
import com.pulseguard.service.model.MonitoredService;

import java.time.Instant;
import java.util.UUID;

public record IncidentChangedEvent(
        IncidentEventAction action,
        UUID incidentId,
        UUID serviceId,
        String serviceName,
        IncidentType incidentType,
        IncidentSeverity severity,
        IncidentStatus status,
        String summary,
        long occurrenceCount,
        Instant occurredAt
) {

    public static IncidentChangedEvent from(
            IncidentEventAction action,
            Incident incident,
            MonitoredService service,
            Instant occurredAt
    ) {
        Instant effectiveOccurredAt = occurredAt != null ? occurredAt : Instant.now();
        return new IncidentChangedEvent(
                action,
                incident.getId(),
                service.getId(),
                service.getName(),
                incident.getIncidentType(),
                incident.getSeverity(),
                incident.getStatus(),
                incident.getSummary(),
                incident.getOccurrenceCount(),
                effectiveOccurredAt
        );
    }
}

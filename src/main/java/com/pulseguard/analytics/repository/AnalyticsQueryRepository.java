package com.pulseguard.analytics.repository;

import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.incident.model.IncidentSeverity;
import com.pulseguard.incident.model.IncidentStatus;
import com.pulseguard.notification.model.OutboxStatus;
import com.pulseguard.service.model.ServiceStatus;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Repository
public class AnalyticsQueryRepository {

    public static final int MAX_CHECK_SAMPLES = 10_000;
    public static final int MAX_INCIDENT_SAMPLES = 10_000;

    private static final List<OutboxStatus> ACTIVE_OR_DEAD_OUTBOX_STATUSES = List.of(
            OutboxStatus.PENDING,
            OutboxStatus.PROCESSING,
            OutboxStatus.DEAD
    );

    private final EntityManager entityManager;

    public AnalyticsQueryRepository(EntityManager entityManager) {
        this.entityManager = Objects.requireNonNull(entityManager, "entityManager must not be null");
    }

    public Optional<ServiceSnapshot> findServiceSnapshot(UUID serviceId) {
        Objects.requireNonNull(serviceId, "serviceId must not be null");
        List<ServiceSnapshot> results = entityManager.createQuery(
                        """
                        SELECT new com.pulseguard.analytics.repository.ServiceSnapshot(
                            s.id, s.name, s.status, s.enabled
                        )
                        FROM MonitoredService s
                        WHERE s.id = :serviceId
                        """,
                        ServiceSnapshot.class
                )
                .setParameter("serviceId", serviceId)
                .setMaxResults(1)
                .getResultList();
        return results.isEmpty() ? Optional.empty() : Optional.of(results.get(0));
    }

    public FleetServiceCounts fetchFleetServiceCounts() {
        List<Object[]> rows = entityManager.createQuery(
                        """
                        SELECT s.enabled, s.status, COUNT(s)
                        FROM MonitoredService s
                        GROUP BY s.enabled, s.status
                        """,
                        Object[].class
                )
                .getResultList();

        long total = 0L;
        long enabled = 0L;
        long disabled = 0L;
        long healthy = 0L;
        long degraded = 0L;
        long unhealthy = 0L;
        long unknown = 0L;

        for (Object[] row : rows) {
            boolean isEnabled = Boolean.TRUE.equals(row[0]);
            ServiceStatus status = (ServiceStatus) row[1];
            long count = ((Number) row[2]).longValue();

            total += count;
            if (isEnabled) {
                enabled += count;
            } else {
                disabled += count;
            }

            if (status != null) {
                switch (status) {
                    case HEALTHY -> healthy += count;
                    case DEGRADED -> degraded += count;
                    case UNHEALTHY -> unhealthy += count;
                    case UNKNOWN -> unknown += count;
                }
            }
        }

        return new FleetServiceCounts(total, enabled, disabled, healthy, degraded, unhealthy, unknown);
    }

    public FleetIncidentCounts fetchFleetIncidentCounts(Instant since, Instant until) {
        Objects.requireNonNull(since, "since must not be null");
        Objects.requireNonNull(until, "until must not be null");

        List<Object[]> openRows = entityManager.createQuery(
                        """
                        SELECT i.severity, COUNT(i)
                        FROM Incident i
                        WHERE i.status = :openStatus
                        GROUP BY i.severity
                        """,
                        Object[].class
                )
                .setParameter("openStatus", IncidentStatus.OPEN)
                .getResultList();

        long openTotal = 0L;
        long openCritical = 0L;
        long openWarning = 0L;

        for (Object[] row : openRows) {
            IncidentSeverity severity = (IncidentSeverity) row[0];
            long count = ((Number) row[1]).longValue();
            openTotal += count;
            if (severity == IncidentSeverity.CRITICAL) {
                openCritical += count;
            } else if (severity == IncidentSeverity.WARNING) {
                openWarning += count;
            }
        }

        Long resolvedCount = entityManager.createQuery(
                        """
                        SELECT COUNT(i)
                        FROM Incident i
                        WHERE i.status = :resolvedStatus
                          AND i.resolvedAt >= :since
                          AND i.resolvedAt <= :until
                        """,
                        Long.class
                )
                .setParameter("resolvedStatus", IncidentStatus.RESOLVED)
                .setParameter("since", since)
                .setParameter("until", until)
                .getSingleResult();

        return new FleetIncidentCounts(
                openTotal,
                openCritical,
                openWarning,
                resolvedCount != null ? resolvedCount : 0L
        );
    }

    public FleetNotificationCounts fetchFleetNotificationCounts(Instant since, Instant until) {
        Objects.requireNonNull(since, "since must not be null");
        Objects.requireNonNull(until, "until must not be null");

        List<Object[]> statusRows = entityManager.createQuery(
                        """
                        SELECT n.status, COUNT(n)
                        FROM NotificationOutbox n
                        WHERE n.status IN :statuses
                        GROUP BY n.status
                        """,
                        Object[].class
                )
                .setParameter("statuses", ACTIVE_OR_DEAD_OUTBOX_STATUSES)
                .getResultList();

        long pending = 0L;
        long processing = 0L;
        long dead = 0L;

        for (Object[] row : statusRows) {
            OutboxStatus status = (OutboxStatus) row[0];
            long count = ((Number) row[1]).longValue();
            if (status == OutboxStatus.PENDING) {
                pending += count;
            } else if (status == OutboxStatus.PROCESSING) {
                processing += count;
            } else if (status == OutboxStatus.DEAD) {
                dead += count;
            }
        }

        Long deliveredCount = entityManager.createQuery(
                        """
                        SELECT COUNT(n)
                        FROM NotificationOutbox n
                        WHERE n.status = :deliveredStatus
                          AND n.deliveredAt >= :since
                          AND n.deliveredAt <= :until
                        """,
                        Long.class
                )
                .setParameter("deliveredStatus", OutboxStatus.DELIVERED)
                .setParameter("since", since)
                .setParameter("until", until)
                .getSingleResult();

        return new FleetNotificationCounts(
                pending,
                processing,
                deliveredCount != null ? deliveredCount : 0L,
                dead
        );
    }

    public FleetCheckCounts fetchFleetCheckCounts(Instant since, Instant until) {
        Objects.requireNonNull(since, "since must not be null");
        Objects.requireNonNull(until, "until must not be null");

        List<Object[]> rows = entityManager.createQuery(
                        """
                        SELECT h.result, COUNT(h)
                        FROM HealthCheck h
                        WHERE h.checkedAt >= :since
                          AND h.checkedAt <= :until
                        GROUP BY h.result
                        """,
                        Object[].class
                )
                .setParameter("since", since)
                .setParameter("until", until)
                .getResultList();

        long success = 0L;
        long failure = 0L;
        long timeout = 0L;

        for (Object[] row : rows) {
            HealthCheckResult result = (HealthCheckResult) row[0];
            long count = ((Number) row[1]).longValue();
            if (result == HealthCheckResult.SUCCESS) {
                success += count;
            } else if (result == HealthCheckResult.FAILURE) {
                failure += count;
            } else if (result == HealthCheckResult.TIMEOUT) {
                timeout += count;
            }
        }

        return new FleetCheckCounts(success + failure + timeout, success, failure, timeout);
    }

    public List<HealthCheckSample> findHealthCheckSamples(UUID serviceId, Instant windowStart, Instant windowEnd) {
        return findHealthCheckSamples(serviceId, windowStart, windowEnd, MAX_CHECK_SAMPLES);
    }

    public List<HealthCheckSample> findHealthCheckSamples(
            UUID serviceId,
            Instant windowStart,
            Instant windowEnd,
            int maxResults
    ) {
        Objects.requireNonNull(serviceId, "serviceId must not be null");
        Objects.requireNonNull(windowStart, "windowStart must not be null");
        Objects.requireNonNull(windowEnd, "windowEnd must not be null");

        int boundedMax = Math.max(1, Math.min(maxResults, MAX_CHECK_SAMPLES));
        List<HealthCheckSample> newestFirst = entityManager.createQuery(
                        """
                        SELECT new com.pulseguard.analytics.repository.HealthCheckSample(
                            h.checkedAt, h.result, h.responseTimeMs
                        )
                        FROM HealthCheck h
                        WHERE h.service.id = :serviceId
                          AND h.checkedAt >= :windowStart
                          AND h.checkedAt <= :windowEnd
                        ORDER BY h.checkedAt DESC
                        """,
                        HealthCheckSample.class
                )
                .setParameter("serviceId", serviceId)
                .setParameter("windowStart", windowStart)
                .setParameter("windowEnd", windowEnd)
                .setMaxResults(boundedMax)
                .getResultList();

        List<HealthCheckSample> chronological = new ArrayList<>(newestFirst);
        Collections.reverse(chronological);
        return chronological;
    }

    public List<IncidentInterval> findIncidentIntervals(UUID serviceId, Instant windowStart, Instant windowEnd) {
        return findIncidentIntervals(serviceId, windowStart, windowEnd, MAX_INCIDENT_SAMPLES);
    }

    public List<IncidentInterval> findIncidentIntervals(
            UUID serviceId,
            Instant windowStart,
            Instant windowEnd,
            int maxResults
    ) {
        Objects.requireNonNull(serviceId, "serviceId must not be null");
        Objects.requireNonNull(windowStart, "windowStart must not be null");
        Objects.requireNonNull(windowEnd, "windowEnd must not be null");

        int boundedMax = Math.max(1, Math.min(maxResults, MAX_INCIDENT_SAMPLES));
        List<IncidentInterval> newestFirst = entityManager.createQuery(
                        """
                        SELECT new com.pulseguard.analytics.repository.IncidentInterval(
                            i.status, i.startedAt, i.resolvedAt
                        )
                        FROM Incident i
                        WHERE i.service.id = :serviceId
                          AND i.startedAt <= :windowEnd
                          AND (i.resolvedAt IS NULL OR i.resolvedAt >= :windowStart)
                        ORDER BY i.startedAt DESC
                        """,
                        IncidentInterval.class
                )
                .setParameter("serviceId", serviceId)
                .setParameter("windowStart", windowStart)
                .setParameter("windowEnd", windowEnd)
                .setMaxResults(boundedMax)
                .getResultList();

        List<IncidentInterval> chronological = new ArrayList<>(newestFirst);
        Collections.reverse(chronological);
        return chronological;
    }
}

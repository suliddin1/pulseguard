package com.pulseguard.analytics.repository;

import com.pulseguard.healthcheck.model.HealthCheck;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.incident.model.Incident;
import com.pulseguard.incident.model.IncidentSeverity;
import com.pulseguard.incident.model.IncidentStatus;
import com.pulseguard.incident.model.IncidentType;
import com.pulseguard.notification.model.NotificationChannelType;
import com.pulseguard.notification.model.NotificationEventType;
import com.pulseguard.notification.model.NotificationOutbox;
import com.pulseguard.notification.model.OutboxStatus;
import com.pulseguard.notification.repository.NotificationOutboxRepository;
import com.pulseguard.service.model.MonitoredService;
import com.pulseguard.service.model.ServiceStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@ActiveProfiles("test")
@Import(AnalyticsQueryRepository.class)
class AnalyticsQueryRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-06-15T12:00:00Z");
    private static final Instant SINCE_24H = NOW.minus(Duration.ofHours(24));

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private AnalyticsQueryRepository analyticsQueryRepository;

    @Autowired
    private NotificationOutboxRepository outboxRepository;

    @Test
    @DisplayName("Returns zeros and empty results when database has no rows")
    void emptyDatabaseQueries() {
        assertThat(analyticsQueryRepository.fetchFleetServiceCounts())
                .isEqualTo(new FleetServiceCounts(0, 0, 0, 0, 0, 0, 0));
        assertThat(analyticsQueryRepository.fetchFleetIncidentCounts(SINCE_24H, NOW))
                .isEqualTo(new FleetIncidentCounts(0, 0, 0, 0));
        assertThat(analyticsQueryRepository.fetchFleetNotificationCounts(SINCE_24H, NOW))
                .isEqualTo(new FleetNotificationCounts(0, 0, 0, 0));
        assertThat(analyticsQueryRepository.fetchFleetCheckCounts(SINCE_24H, NOW))
                .isEqualTo(new FleetCheckCounts(0, 0, 0, 0));
        assertThat(analyticsQueryRepository.findServiceSnapshot(UUID.randomUUID())).isEmpty();
    }

    @Test
    @DisplayName("Aggregates fleet services, incidents, notifications, and checks with 24h boundary filtering")
    void fleetOverviewQueries() {
        MonitoredService s1 = persistService("Service Healthy", ServiceStatus.HEALTHY, true);
        MonitoredService s2 = persistService("Service Degraded", ServiceStatus.DEGRADED, true);
        MonitoredService s3 = persistService("Service Unhealthy", ServiceStatus.UNHEALTHY, true);
        MonitoredService s4 = persistService("Service Unknown Disabled", ServiceStatus.UNKNOWN, false);

        // Incidents: 1 open critical, 1 open warning, 1 resolved within 24h, 1 resolved >24h ago
        persistIncident(s3, IncidentType.SERVICE_UNAVAILABLE, IncidentSeverity.CRITICAL, NOW.minusSeconds(3600), null);
        persistIncident(s2, IncidentType.HIGH_LATENCY, IncidentSeverity.WARNING, NOW.minusSeconds(1800), null);
        persistIncident(s1, IncidentType.HIGH_ERROR_RATE, IncidentSeverity.WARNING, NOW.minusSeconds(7200), NOW.minusSeconds(600));
        persistIncident(s1, IncidentType.SERVICE_UNAVAILABLE, IncidentSeverity.CRITICAL,
                SINCE_24H.minusSeconds(7200), SINCE_24H.minusSeconds(3600));

        // Health checks: 2 success, 1 failure, 1 timeout in last 24h + 1 old check outside 24h
        entityManager.persist(new HealthCheck(s1, NOW.minusSeconds(600), 50L, 200, HealthCheckResult.SUCCESS, null));
        entityManager.persist(new HealthCheck(s1, NOW.minusSeconds(300), 80L, 200, HealthCheckResult.SUCCESS, null));
        entityManager.persist(new HealthCheck(s3, NOW.minusSeconds(200), 400L, 503, HealthCheckResult.FAILURE, "503"));
        entityManager.persist(new HealthCheck(s3, NOW.minusSeconds(100), 5000L, null, HealthCheckResult.TIMEOUT, "timeout"));
        entityManager.persist(new HealthCheck(s1, SINCE_24H.minusSeconds(60), 40L, 200, HealthCheckResult.SUCCESS, null));

        // Notifications: 1 pending, 1 processing, 1 dead, 1 delivered in last 24h, 1 delivered >24h ago
        NotificationOutbox pending = persistOutbox(s1.getId(), NOW.minusSeconds(1000));
        NotificationOutbox processing = persistOutbox(s1.getId(), NOW.minusSeconds(900));
        NotificationOutbox dead = persistOutbox(s1.getId(), NOW.minusSeconds(800));
        NotificationOutbox deliveredRecent = persistOutbox(s1.getId(), NOW.minusSeconds(700));
        NotificationOutbox deliveredOld = persistOutbox(s1.getId(), SINCE_24H.minusSeconds(7200));
        entityManager.flush();

        // Transition states via existing outbox compare-and-set methods
        outboxRepository.claim(processing.getId(), "tok-proc", NOW.plusSeconds(120), NOW.minusSeconds(500),
                OutboxStatus.PENDING, OutboxStatus.PROCESSING);
        outboxRepository.claim(dead.getId(), "tok-dead", NOW.plusSeconds(120), NOW.minusSeconds(500),
                OutboxStatus.PENDING, OutboxStatus.PROCESSING);
        outboxRepository.completeDead(dead.getId(), "tok-dead", NOW.minusSeconds(400), "500", 500,
                OutboxStatus.DEAD, OutboxStatus.PROCESSING);
        outboxRepository.claim(deliveredRecent.getId(), "tok-del-1", NOW.plusSeconds(120), NOW.minusSeconds(500),
                OutboxStatus.PENDING, OutboxStatus.PROCESSING);
        outboxRepository.completeDelivered(deliveredRecent.getId(), "tok-del-1", NOW.minusSeconds(300), 200,
                OutboxStatus.DELIVERED, OutboxStatus.PROCESSING);
        outboxRepository.claim(deliveredOld.getId(), "tok-del-2", SINCE_24H.minusSeconds(3600), SINCE_24H.minusSeconds(5000),
                OutboxStatus.PENDING, OutboxStatus.PROCESSING);
        outboxRepository.completeDelivered(deliveredOld.getId(), "tok-del-2", SINCE_24H.minusSeconds(4000), 200,
                OutboxStatus.DELIVERED, OutboxStatus.PROCESSING);
        entityManager.clear();

        assertThat(pending.getId()).isNotNull();
        assertThat(analyticsQueryRepository.fetchFleetServiceCounts())
                .isEqualTo(new FleetServiceCounts(4, 3, 1, 1, 1, 1, 1));
        assertThat(analyticsQueryRepository.fetchFleetIncidentCounts(SINCE_24H, NOW))
                .isEqualTo(new FleetIncidentCounts(2, 1, 1, 1));
        assertThat(analyticsQueryRepository.fetchFleetNotificationCounts(SINCE_24H, NOW))
                .isEqualTo(new FleetNotificationCounts(1, 1, 1, 1));
        assertThat(analyticsQueryRepository.fetchFleetCheckCounts(SINCE_24H, NOW))
                .isEqualTo(new FleetCheckCounts(4, 2, 1, 1));

        Optional<ServiceSnapshot> snapshot = analyticsQueryRepository.findServiceSnapshot(s4.getId());
        assertThat(snapshot).isPresent();
        assertThat(snapshot.get()).isEqualTo(new ServiceSnapshot(s4.getId(), "Service Unknown Disabled", ServiceStatus.UNKNOWN, false));
    }

    @Test
    @DisplayName("findHealthCheckSamples orders chronologically, isolates services, and enforces maxResults bound")
    void findHealthCheckSamples_ChronologicalAndBounded() {
        MonitoredService target = persistService("Target API", ServiceStatus.HEALTHY, true);
        MonitoredService other = persistService("Other API", ServiceStatus.HEALTHY, true);

        Instant windowStart = NOW.minus(Duration.ofHours(2));
        // Insert out-of-order timestamps
        entityManager.persist(new HealthCheck(target, windowStart.plusSeconds(300), 30L, 200, HealthCheckResult.SUCCESS, null));
        entityManager.persist(new HealthCheck(target, windowStart.plusSeconds(100), 10L, 200, HealthCheckResult.SUCCESS, null));
        entityManager.persist(new HealthCheck(target, windowStart.plusSeconds(500), 50L, 200, HealthCheckResult.SUCCESS, null));
        entityManager.persist(new HealthCheck(target, windowStart.plusSeconds(200), 20L, 200, HealthCheckResult.SUCCESS, null));
        entityManager.persist(new HealthCheck(target, windowStart.plusSeconds(400), 40L, 500, HealthCheckResult.FAILURE, "err"));
        // Outside window and other service
        entityManager.persist(new HealthCheck(target, windowStart.minusSeconds(1), 99L, 200, HealthCheckResult.SUCCESS, null));
        entityManager.persist(new HealthCheck(other, windowStart.plusSeconds(150), 15L, 200, HealthCheckResult.SUCCESS, null));
        entityManager.flush();

        List<HealthCheckSample> all = analyticsQueryRepository.findHealthCheckSamples(target.getId(), windowStart, NOW);
        assertThat(all).extracting(HealthCheckSample::responseTimeMs).containsExactly(10L, 20L, 30L, 40L, 50L);

        List<HealthCheckSample> bounded = analyticsQueryRepository.findHealthCheckSamples(target.getId(), windowStart, NOW, 3);
        assertThat(bounded).hasSize(3);
        assertThat(bounded).extracting(HealthCheckSample::responseTimeMs).containsExactly(30L, 40L, 50L);
    }

    @Test
    @DisplayName("findIncidentIntervals returns only incidents overlapping [windowStart, windowEnd]")
    void findIncidentIntervals_OverlapSemantics() {
        MonitoredService service = persistService("Overlap API", ServiceStatus.UNHEALTHY, true);
        Instant windowStart = NOW.minus(Duration.ofHours(2));
        Instant windowEnd = NOW.minus(Duration.ofHours(1));

        // 1. Fully before window -> excluded
        persistIncident(service, IncidentType.SERVICE_UNAVAILABLE, IncidentSeverity.CRITICAL,
                windowStart.minusSeconds(1200), windowStart.minusSeconds(60));
        // 2. Started before window, resolved inside window -> included
        persistIncident(service, IncidentType.HIGH_LATENCY, IncidentSeverity.WARNING,
                windowStart.minusSeconds(600), windowStart.plusSeconds(600));
        // 3. Fully inside window -> included
        persistIncident(service, IncidentType.HIGH_ERROR_RATE, IncidentSeverity.WARNING,
                windowStart.plusSeconds(900), windowStart.plusSeconds(1800));
        // 4. Started inside window, resolved after windowEnd -> included
        persistIncident(service, IncidentType.SERVICE_UNAVAILABLE, IncidentSeverity.CRITICAL,
                windowStart.plusSeconds(2400), windowEnd.plusSeconds(600));
        // 5. Started before window, still OPEN -> included
        persistIncident(service, IncidentType.HIGH_LATENCY, IncidentSeverity.CRITICAL,
                windowStart.minusSeconds(300), null);
        // 6. Started after windowEnd -> excluded
        persistIncident(service, IncidentType.HIGH_ERROR_RATE, IncidentSeverity.WARNING,
                windowEnd.plusSeconds(60), windowEnd.plusSeconds(120));
        entityManager.flush();

        List<IncidentInterval> overlapping = analyticsQueryRepository.findIncidentIntervals(
                service.getId(), windowStart, windowEnd
        );

        assertThat(overlapping).hasSize(4);
        assertThat(overlapping).extracting(IncidentInterval::status)
                .containsExactlyInAnyOrder(
                        IncidentStatus.RESOLVED,
                        IncidentStatus.RESOLVED,
                        IncidentStatus.RESOLVED,
                        IncidentStatus.OPEN
                );
    }

    private MonitoredService persistService(String name, ServiceStatus status, boolean enabled) {
        MonitoredService service = new MonitoredService(name, null, "https://example.com/" + name.replace(" ", "-"), 60, 5000);
        service.updateStatus(status);
        if (!enabled) {
            service.disable();
        }
        entityManager.persist(service);
        return service;
    }

    private void persistIncident(
            MonitoredService service,
            IncidentType type,
            IncidentSeverity severity,
            Instant startedAt,
            Instant resolvedAt
    ) {
        Incident incident = new Incident(service, type, severity, "Incident " + type, "details", startedAt);
        if (resolvedAt != null) {
            incident.resolve(resolvedAt, "recovered");
        }
        entityManager.persist(incident);
    }

    private NotificationOutbox persistOutbox(UUID serviceId, Instant createdAt) {
        NotificationOutbox outbox = new NotificationOutbox(
                UUID.randomUUID(),
                NotificationChannelType.WEBHOOK,
                NotificationEventType.INCIDENT_OPENED,
                UUID.randomUUID(),
                serviceId,
                "{\"event\":\"test\"}",
                createdAt
        );
        entityManager.persist(outbox);
        return outbox;
    }
}

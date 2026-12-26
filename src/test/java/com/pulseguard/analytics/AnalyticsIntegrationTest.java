package com.pulseguard.analytics;

import com.pulseguard.analytics.dto.FleetOverviewResponse;
import com.pulseguard.analytics.dto.ServiceAnalyticsResponse;
import com.pulseguard.healthcheck.model.HealthCheck;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.healthcheck.repository.HealthCheckRepository;
import com.pulseguard.incident.model.Incident;
import com.pulseguard.incident.model.IncidentSeverity;
import com.pulseguard.incident.model.IncidentType;
import com.pulseguard.incident.repository.IncidentRepository;
import com.pulseguard.notification.model.NotificationChannelType;
import com.pulseguard.notification.model.NotificationEventType;
import com.pulseguard.notification.model.NotificationOutbox;
import com.pulseguard.notification.model.OutboxStatus;
import com.pulseguard.notification.repository.NotificationOutboxRepository;
import com.pulseguard.service.model.MonitoredService;
import com.pulseguard.service.model.ServiceStatus;
import com.pulseguard.service.repository.ServiceRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AnalyticsIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ServiceRepository serviceRepository;

    @Autowired
    private HealthCheckRepository healthCheckRepository;

    @Autowired
    private IncidentRepository incidentRepository;

    @Autowired
    private NotificationOutboxRepository outboxRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    @AfterEach
    void cleanDatabase() {
        outboxRepository.deleteAll();
        incidentRepository.deleteAll();
        healthCheckRepository.deleteAll();
        serviceRepository.deleteAll();
    }

    @Test
    @DisplayName("GET /api/v1/analytics/overview returns empty zeroes and null uptime on empty database")
    void overviewEndpoint_EmptyDatabase() {
        ResponseEntity<FleetOverviewResponse> response = restTemplate.getForEntity(
                "/api/v1/analytics/overview",
                FleetOverviewResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        FleetOverviewResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.generatedAt()).isNotNull();
        assertThat(body.services()).isEqualTo(new FleetOverviewResponse.ServicesSummary(0, 0, 0, 0, 0, 0, 0));
        assertThat(body.incidents()).isEqualTo(new FleetOverviewResponse.IncidentsSummary(0, 0, 0, 0));
        assertThat(body.notifications()).isEqualTo(new FleetOverviewResponse.NotificationsSummary(0, 0, 0, 0));
        assertThat(body.checksLast24h()).isEqualTo(new FleetOverviewResponse.ChecksSummary(0, 0, 0, 0, null));
    }

    @Test
    @DisplayName("GET /api/v1/analytics/overview returns multi-service fleet breakdown")
    void overviewEndpoint_MultiServiceFleet() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        MonitoredService healthy = new MonitoredService("Billing API", null, "https://billing.example.com/health", 60, 5000);
        healthy.updateStatus(ServiceStatus.HEALTHY);
        MonitoredService degraded = new MonitoredService("Search API", null, "https://search.example.com/health", 60, 5000);
        degraded.updateStatus(ServiceStatus.DEGRADED);
        MonitoredService disabled = new MonitoredService("Legacy API", null, "https://legacy.example.com/health", 60, 5000);
        disabled.updateStatus(ServiceStatus.UNHEALTHY);
        disabled.disable();
        serviceRepository.saveAll(java.util.List.of(healthy, degraded, disabled));

        healthCheckRepository.saveAll(java.util.List.of(
                new HealthCheck(healthy, now.minusSeconds(300), 40L, 200, HealthCheckResult.SUCCESS, null),
                new HealthCheck(healthy, now.minusSeconds(200), 60L, 200, HealthCheckResult.SUCCESS, null),
                new HealthCheck(degraded, now.minusSeconds(100), 500L, 500, HealthCheckResult.FAILURE, "HTTP 500"),
                new HealthCheck(degraded, now.minusSeconds(50), 5000L, null, HealthCheckResult.TIMEOUT, "timeout"),
                // Older than 24h -> must be excluded from checksLast24h
                new HealthCheck(healthy, now.minus(Duration.ofHours(30)), 30L, 200, HealthCheckResult.SUCCESS, null)
        ));

        Incident openCritical = new Incident(disabled, IncidentType.SERVICE_UNAVAILABLE, IncidentSeverity.CRITICAL,
                "Service down", null, now.minusSeconds(1200));
        Incident openWarning = new Incident(degraded, IncidentType.HIGH_LATENCY, IncidentSeverity.WARNING,
                "High latency", null, now.minusSeconds(600));
        Incident resolvedRecent = new Incident(healthy, IncidentType.HIGH_ERROR_RATE, IncidentSeverity.WARNING,
                "Burst errors", null, now.minusSeconds(3600));
        resolvedRecent.resolve(now.minusSeconds(1800), "Recovered");
        incidentRepository.saveAll(java.util.List.of(openCritical, openWarning, resolvedRecent));

        NotificationOutbox pending = outboxRepository.save(new NotificationOutbox(
                UUID.randomUUID(), NotificationChannelType.WEBHOOK, NotificationEventType.INCIDENT_OPENED,
                openCritical.getId(), disabled.getId(), "{\"id\":1}", now.minusSeconds(500)));
        NotificationOutbox delivered = outboxRepository.save(new NotificationOutbox(
                UUID.randomUUID(), NotificationChannelType.SLACK, NotificationEventType.INCIDENT_RESOLVED,
                resolvedRecent.getId(), healthy.getId(), "{\"id\":2}", now.minusSeconds(400)));
        NotificationOutbox dead = outboxRepository.save(new NotificationOutbox(
                UUID.randomUUID(), NotificationChannelType.WEBHOOK, NotificationEventType.INCIDENT_OPENED,
                openWarning.getId(), degraded.getId(), "{\"id\":3}", now.minusSeconds(300)));

        transactionTemplate.executeWithoutResult(status -> {
            outboxRepository.claim(delivered.getId(), "tok-1", now.plusSeconds(120), now.minusSeconds(200),
                    OutboxStatus.PENDING, OutboxStatus.PROCESSING);
            outboxRepository.completeDelivered(delivered.getId(), "tok-1", now.minusSeconds(100), 200,
                    OutboxStatus.DELIVERED, OutboxStatus.PROCESSING);
            outboxRepository.claim(dead.getId(), "tok-2", now.plusSeconds(120), now.minusSeconds(200),
                    OutboxStatus.PENDING, OutboxStatus.PROCESSING);
            outboxRepository.completeDead(dead.getId(), "tok-2", now.minusSeconds(100), "HTTP 500", 500,
                    OutboxStatus.DEAD, OutboxStatus.PROCESSING);
        });
        assertThat(pending.getId()).isNotNull();

        ResponseEntity<FleetOverviewResponse> response = restTemplate.getForEntity(
                "/api/v1/analytics/overview",
                FleetOverviewResponse.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        FleetOverviewResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.services()).isEqualTo(new FleetOverviewResponse.ServicesSummary(3, 2, 1, 1, 1, 1, 0));
        assertThat(body.incidents()).isEqualTo(new FleetOverviewResponse.IncidentsSummary(2, 1, 1, 1));
        assertThat(body.notifications()).isEqualTo(new FleetOverviewResponse.NotificationsSummary(1, 0, 1, 1));
        assertThat(body.checksLast24h()).isEqualTo(new FleetOverviewResponse.ChecksSummary(4, 2, 1, 1, 50.0));
    }

    @Test
    @DisplayName("GET /api/v1/services/{id}/analytics computes percentiles, MTTR, overlapping downtime, and custom buckets end-to-end")
    void serviceAnalyticsEndpoint_EndToEndWithOverlappingIncidents() {
        MonitoredService service = new MonitoredService("Core Gateway", null, "https://gateway.example.com/health", 30, 3000);
        service.updateStatus(ServiceStatus.HEALTHY);
        serviceRepository.save(service);

        Instant from = Instant.parse("2026-06-15T06:00:00Z");
        Instant to = Instant.parse("2026-06-15T12:00:00Z"); // 6 hours, 6 buckets of 1 hour

        healthCheckRepository.saveAll(java.util.List.of(
                new HealthCheck(service, from.plusSeconds(300), 50L, 200, HealthCheckResult.SUCCESS, null),
                new HealthCheck(service, from.plusSeconds(1200), 100L, 200, HealthCheckResult.SUCCESS, null),
                new HealthCheck(service, from.plusSeconds(4000), 150L, 200, HealthCheckResult.SUCCESS, null),
                new HealthCheck(service, from.plusSeconds(4500), 200L, 200, HealthCheckResult.SUCCESS, null),
                new HealthCheck(service, from.plusSeconds(8000), 900L, 503, HealthCheckResult.FAILURE, "HTTP 503")
        ));

        // Two overlapping resolved incidents of different types:
        // [07:00, 07:20] (1200s) and [07:10, 07:30] (1200s) -> merged downtime = 1800s, MTTR = 1200.0s
        Incident inc1 = new Incident(service, IncidentType.SERVICE_UNAVAILABLE, IncidentSeverity.CRITICAL,
                "Unavailable", null, from.plusSeconds(3600));
        inc1.resolve(from.plusSeconds(4800), "recovered");
        Incident inc2 = new Incident(service, IncidentType.HIGH_ERROR_RATE, IncidentSeverity.WARNING,
                "Error spike", null, from.plusSeconds(4200));
        inc2.resolve(from.plusSeconds(5400), "recovered");
        incidentRepository.saveAll(java.util.List.of(inc1, inc2));

        String url = String.format("/api/v1/services/%s/analytics?from=%s&to=%s&buckets=6", service.getId(), from, to);
        ResponseEntity<ServiceAnalyticsResponse> response = restTemplate.getForEntity(url, ServiceAnalyticsResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        ServiceAnalyticsResponse body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.serviceId()).isEqualTo(service.getId());
        assertThat(body.serviceName()).isEqualTo("Core Gateway");
        assertThat(body.windowStart()).isEqualTo(from);
        assertThat(body.windowEnd()).isEqualTo(to);
        assertThat(body.totalChecks()).isEqualTo(5);
        assertThat(body.successChecks()).isEqualTo(4);
        assertThat(body.failureChecks()).isEqualTo(1);
        assertThat(body.timeoutChecks()).isZero();
        assertThat(body.uptimePercent()).isEqualTo(80.0);
        assertThat(body.errorRate()).isEqualTo(0.2);

        // Latencies: [50, 100, 150, 200] -> min=50, avg=125.0, p50=125.0, p95=192.5, p99=198.5, max=200
        assertThat(body.latency().minMs()).isEqualTo(50L);
        assertThat(body.latency().avgMs()).isEqualTo(125.0);
        assertThat(body.latency().p50Ms()).isEqualTo(125.0);
        assertThat(body.latency().p95Ms()).isEqualTo(192.5);
        assertThat(body.latency().p99Ms()).isEqualTo(198.5);
        assertThat(body.latency().maxMs()).isEqualTo(200L);

        assertThat(body.incidents().totalInWindow()).isEqualTo(2);
        assertThat(body.incidents().openCount()).isZero();
        assertThat(body.incidents().resolvedInWindow()).isEqualTo(2);
        assertThat(body.incidents().mttrSeconds()).isEqualTo(1200.0);
        assertThat(body.incidents().totalDowntimeSeconds()).isEqualTo(1800L);

        assertThat(body.series()).hasSize(6);
        assertThat(body.series().get(0).totalChecks()).isEqualTo(2);
        assertThat(body.series().get(1).totalChecks()).isEqualTo(2);
        assertThat(body.series().get(2).totalChecks()).isEqualTo(1);
        assertThat(body.series().get(2).uptimePercent()).isEqualTo(0.0);
        assertThat(body.series().get(3).totalChecks()).isZero();
        assertThat(body.series().get(3).uptimePercent()).isNull();
    }

    @Test
    @DisplayName("GET /api/v1/services/{id}/analytics returns 404 for unknown service and 400 for invalid parameters")
    void serviceAnalyticsEndpoint_ErrorCases() {
        MonitoredService service = serviceRepository.save(
                new MonitoredService("Error Test API", null, "https://err.example.com/health", 60, 5000)
        );

        // 404 Not Found
        ResponseEntity<Map> notFound = restTemplate.getForEntity(
                "/api/v1/services/" + UUID.randomUUID() + "/analytics", Map.class);
        assertThat(notFound.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // 400 Invalid window
        ResponseEntity<Map> badWindow = restTemplate.getForEntity(
                "/api/v1/services/" + service.getId() + "/analytics?window=invalid", Map.class);
        assertThat(badWindow.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 400 Window exceeding 90 days
        ResponseEntity<Map> tooLong = restTemplate.getForEntity(
                "/api/v1/services/" + service.getId() + "/analytics?window=91d", Map.class);
        assertThat(tooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 400 Buckets out of bounds
        ResponseEntity<Map> badBuckets = restTemplate.getForEntity(
                "/api/v1/services/" + service.getId() + "/analytics?buckets=97", Map.class);
        assertThat(badBuckets.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 400 from >= to
        ResponseEntity<Map> badRange = restTemplate.getForEntity(
                "/api/v1/services/" + service.getId() + "/analytics?from=2026-06-15T12:00:00Z&to=2026-06-15T10:00:00Z",
                Map.class);
        assertThat(badRange.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 400 buckets = 0
        ResponseEntity<Map> zeroBuckets = restTemplate.getForEntity(
                "/api/v1/services/" + service.getId() + "/analytics?buckets=0", Map.class);
        assertThat(zeroBuckets.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 400 from/to span > 90 days
        ResponseEntity<Map> spanTooLong = restTemplate.getForEntity(
                "/api/v1/services/" + service.getId() + "/analytics?from=2026-01-01T00:00:00Z&to=2026-06-01T00:00:00Z",
                Map.class);
        assertThat(spanTooLong.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("GET /api/v1/services/{id}/analytics handles empty service and shorthand/ISO window params")
    void serviceAnalyticsEndpoint_EmptyServiceAndWindowParams() {
        MonitoredService service = serviceRepository.save(
                new MonitoredService("Fresh Service", null, "https://fresh.example.com/health", 60, 5000)
        );

        ResponseEntity<ServiceAnalyticsResponse> defaultResponse = restTemplate.getForEntity(
                "/api/v1/services/" + service.getId() + "/analytics",
                ServiceAnalyticsResponse.class
        );
        assertThat(defaultResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        ServiceAnalyticsResponse body = defaultResponse.getBody();
        assertThat(body).isNotNull();
        assertThat(body.totalChecks()).isZero();
        assertThat(body.uptimePercent()).isNull();
        assertThat(body.errorRate()).isEqualTo(0.0);
        assertThat(body.latency()).isEqualTo(ServiceAnalyticsResponse.LatencyStats.empty());
        assertThat(body.incidents()).isEqualTo(new ServiceAnalyticsResponse.IncidentStats(0, 0, 0, null, 0));
        assertThat(body.series()).hasSize(24);
        assertThat(Duration.between(body.windowStart(), body.windowEnd())).isEqualTo(Duration.ofHours(24));

        ResponseEntity<ServiceAnalyticsResponse> isoResponse = restTemplate.getForEntity(
                "/api/v1/services/" + service.getId() + "/analytics?window=PT6H&buckets=12",
                ServiceAnalyticsResponse.class
        );
        assertThat(isoResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(isoResponse.getBody()).isNotNull();
        assertThat(Duration.between(isoResponse.getBody().windowStart(), isoResponse.getBody().windowEnd()))
                .isEqualTo(Duration.ofHours(6));
        assertThat(isoResponse.getBody().series()).hasSize(12);
    }
}

package com.pulseguard.analytics.service;

import com.pulseguard.analytics.dto.FleetOverviewResponse;
import com.pulseguard.analytics.dto.ServiceAnalyticsResponse;
import com.pulseguard.analytics.repository.AnalyticsQueryRepository;
import com.pulseguard.analytics.repository.FleetCheckCounts;
import com.pulseguard.analytics.repository.FleetIncidentCounts;
import com.pulseguard.analytics.repository.FleetNotificationCounts;
import com.pulseguard.analytics.repository.FleetServiceCounts;
import com.pulseguard.analytics.repository.HealthCheckSample;
import com.pulseguard.analytics.repository.IncidentInterval;
import com.pulseguard.analytics.repository.ServiceSnapshot;
import com.pulseguard.common.exception.ResourceNotFoundException;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.incident.model.IncidentStatus;
import com.pulseguard.service.model.ServiceStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AnalyticsServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-06-15T12:00:00Z");
    private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

    @Mock
    private AnalyticsQueryRepository repository;

    private AnalyticsServiceImpl analyticsService;

    @BeforeEach
    void setUp() {
        analyticsService = new AnalyticsServiceImpl(repository, FIXED_CLOCK);
    }

    @Test
    @DisplayName("getFleetOverview returns zeros and null globalUptimePercent when database is empty")
    void getFleetOverview_EmptyData() {
        Instant since = FIXED_NOW.minus(Duration.ofHours(24));
        when(repository.fetchFleetServiceCounts()).thenReturn(new FleetServiceCounts(0, 0, 0, 0, 0, 0, 0));
        when(repository.fetchFleetIncidentCounts(since, FIXED_NOW)).thenReturn(new FleetIncidentCounts(0, 0, 0, 0));
        when(repository.fetchFleetNotificationCounts(since, FIXED_NOW)).thenReturn(new FleetNotificationCounts(0, 0, 0, 0));
        when(repository.fetchFleetCheckCounts(since, FIXED_NOW)).thenReturn(new FleetCheckCounts(0, 0, 0, 0));

        FleetOverviewResponse response = analyticsService.getFleetOverview();

        assertThat(response.generatedAt()).isEqualTo(FIXED_NOW);
        assertThat(response.services().total()).isZero();
        assertThat(response.incidents().openTotal()).isZero();
        assertThat(response.notifications().pending()).isZero();
        assertThat(response.checksLast24h().total()).isZero();
        assertThat(response.checksLast24h().globalUptimePercent()).isNull();
    }

    @Test
    @DisplayName("getFleetOverview aggregates multi-service counts and rounds globalUptimePercent to 2 decimals")
    void getFleetOverview_PopulatedData() {
        Instant since = FIXED_NOW.minus(Duration.ofHours(24));
        when(repository.fetchFleetServiceCounts()).thenReturn(new FleetServiceCounts(5, 4, 1, 2, 1, 1, 1));
        when(repository.fetchFleetIncidentCounts(since, FIXED_NOW)).thenReturn(new FleetIncidentCounts(3, 2, 1, 4));
        when(repository.fetchFleetNotificationCounts(since, FIXED_NOW)).thenReturn(new FleetNotificationCounts(2, 1, 15, 3));
        when(repository.fetchFleetCheckCounts(since, FIXED_NOW)).thenReturn(new FleetCheckCounts(3, 2, 1, 0));

        FleetOverviewResponse response = analyticsService.getFleetOverview();

        assertThat(response.generatedAt()).isEqualTo(FIXED_NOW);
        assertThat(response.services()).isEqualTo(new FleetOverviewResponse.ServicesSummary(5, 4, 1, 2, 1, 1, 1));
        assertThat(response.incidents()).isEqualTo(new FleetOverviewResponse.IncidentsSummary(3, 2, 1, 4));
        assertThat(response.notifications()).isEqualTo(new FleetOverviewResponse.NotificationsSummary(2, 1, 15, 3));
        assertThat(response.checksLast24h()).isEqualTo(new FleetOverviewResponse.ChecksSummary(3, 2, 1, 0, 66.67));
    }

    @Test
    @DisplayName("getServiceAnalytics throws ResourceNotFoundException when service does not exist")
    void getServiceAnalytics_MissingService_Throws404() {
        UUID serviceId = UUID.randomUUID();
        when(repository.findServiceSnapshot(serviceId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> analyticsService.getServiceAnalytics(serviceId, "24h", null, null, 24))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("getServiceAnalytics handles empty check and incident data cleanly")
    void getServiceAnalytics_EmptyData() {
        UUID serviceId = UUID.randomUUID();
        Instant windowStart = FIXED_NOW.minus(Duration.ofHours(24));
        when(repository.findServiceSnapshot(serviceId))
                .thenReturn(Optional.of(new ServiceSnapshot(serviceId, "Auth API", ServiceStatus.UNKNOWN, true)));
        when(repository.findHealthCheckSamples(serviceId, windowStart, FIXED_NOW)).thenReturn(List.of());
        when(repository.findIncidentIntervals(serviceId, windowStart, FIXED_NOW)).thenReturn(List.of());

        ServiceAnalyticsResponse response = analyticsService.getServiceAnalytics(serviceId, null, null, null, null);

        assertThat(response.serviceId()).isEqualTo(serviceId);
        assertThat(response.serviceName()).isEqualTo("Auth API");
        assertThat(response.status()).isEqualTo(ServiceStatus.UNKNOWN);
        assertThat(response.enabled()).isTrue();
        assertThat(response.windowStart()).isEqualTo(windowStart);
        assertThat(response.windowEnd()).isEqualTo(FIXED_NOW);
        assertThat(response.totalChecks()).isZero();
        assertThat(response.uptimePercent()).isNull();
        assertThat(response.errorRate()).isEqualTo(0.0);
        assertThat(response.latency()).isEqualTo(ServiceAnalyticsResponse.LatencyStats.empty());
        assertThat(response.incidents()).isEqualTo(new ServiceAnalyticsResponse.IncidentStats(0, 0, 0, null, 0));
        assertThat(response.series()).hasSize(24);
        assertThat(response.series().get(0).bucketStart()).isEqualTo(windowStart);
        assertThat(response.series().get(23).bucketEnd()).isEqualTo(FIXED_NOW);
        assertThat(response.series()).allSatisfy(b -> {
            assertThat(b.totalChecks()).isZero();
            assertThat(b.successChecks()).isZero();
            assertThat(b.uptimePercent()).isNull();
            assertThat(b.avgLatencyMs()).isNull();
            assertThat(b.p95LatencyMs()).isNull();
        });
    }

    @Test
    @DisplayName("getServiceAnalytics returns null latency stats when all checks failed or timed out")
    void getServiceAnalytics_NoSuccessfulChecks() {
        UUID serviceId = UUID.randomUUID();
        Instant windowStart = FIXED_NOW.minus(Duration.ofHours(1));
        when(repository.findServiceSnapshot(serviceId))
                .thenReturn(Optional.of(new ServiceSnapshot(serviceId, "Payments API", ServiceStatus.UNHEALTHY, true)));
        when(repository.findHealthCheckSamples(serviceId, windowStart, FIXED_NOW)).thenReturn(List.of(
                new HealthCheckSample(windowStart.plusSeconds(60), HealthCheckResult.FAILURE, 500L),
                new HealthCheckSample(windowStart.plusSeconds(120), HealthCheckResult.TIMEOUT, 5000L)
        ));
        when(repository.findIncidentIntervals(serviceId, windowStart, FIXED_NOW)).thenReturn(List.of());

        ServiceAnalyticsResponse response = analyticsService.getServiceAnalytics(serviceId, "1h", null, null, 4);

        assertThat(response.totalChecks()).isEqualTo(2);
        assertThat(response.successChecks()).isZero();
        assertThat(response.failureChecks()).isEqualTo(1);
        assertThat(response.timeoutChecks()).isEqualTo(1);
        assertThat(response.uptimePercent()).isEqualTo(0.0);
        assertThat(response.errorRate()).isEqualTo(1.0);
        assertThat(response.latency()).isEqualTo(ServiceAnalyticsResponse.LatencyStats.empty());
        assertThat(response.series()).hasSize(4);
        assertThat(response.series().get(0).totalChecks()).isEqualTo(2);
        assertThat(response.series().get(0).uptimePercent()).isEqualTo(0.0);
        assertThat(response.series().get(0).avgLatencyMs()).isNull();
        assertThat(response.series().get(0).p95LatencyMs()).isNull();
    }

    @Test
    @DisplayName("getServiceAnalytics computes exact latency percentiles, uptime, errorRate, MTTR, overlapping downtime, and buckets")
    void getServiceAnalytics_FullComputation() {
        UUID serviceId = UUID.randomUUID();
        Instant windowStart = FIXED_NOW.minus(Duration.ofHours(4));
        when(repository.findServiceSnapshot(serviceId))
                .thenReturn(Optional.of(new ServiceSnapshot(serviceId, "Orders API", ServiceStatus.DEGRADED, true)));

        // 4 buckets of 1 hour each:
        // Bucket 0 [08:00, 09:00): SUCCESS 100ms at exact windowStart, SUCCESS 200ms at +10m
        // Bucket 1 [09:00, 10:00): FAILURE 800ms, TIMEOUT 5000ms
        // Bucket 2 [10:00, 11:00): empty
        // Bucket 3 [11:00, 12:00]: SUCCESS 300ms, SUCCESS 400ms at exact windowEnd
        List<HealthCheckSample> samples = List.of(
                new HealthCheckSample(windowStart, HealthCheckResult.SUCCESS, 100L),
                new HealthCheckSample(windowStart.plusSeconds(600), HealthCheckResult.SUCCESS, 200L),
                new HealthCheckSample(windowStart.plusSeconds(3600), HealthCheckResult.FAILURE, 800L),
                new HealthCheckSample(windowStart.plusSeconds(4200), HealthCheckResult.TIMEOUT, 5000L),
                new HealthCheckSample(windowStart.plusSeconds(11000), HealthCheckResult.SUCCESS, 300L),
                new HealthCheckSample(FIXED_NOW, HealthCheckResult.SUCCESS, 400L)
        );
        when(repository.findHealthCheckSamples(serviceId, windowStart, FIXED_NOW)).thenReturn(samples);

        // Incidents:
        // 1. Resolved in window: [08:30, 09:00] -> duration 1800s
        // 2. Resolved in window (overlapping #1!): [08:45, 09:15] -> duration 1800s
        //    Merged downtime of #1 and #2 = [08:30, 09:15] = 2700s (not 3600s!)
        // 3. Open in window: [11:50, null] -> clamped [11:50, 12:00] = 600s
        // Total merged downtime = 2700 + 600 = 3300s
        // MTTR across 2 resolved incidents = (1800 + 1800) / 2 = 1800.0s
        List<IncidentInterval> incidents = List.of(
                new IncidentInterval(IncidentStatus.RESOLVED, windowStart.plusSeconds(1800), windowStart.plusSeconds(3600)),
                new IncidentInterval(IncidentStatus.RESOLVED, windowStart.plusSeconds(2700), windowStart.plusSeconds(4500)),
                new IncidentInterval(IncidentStatus.OPEN, FIXED_NOW.minusSeconds(600), null)
        );
        when(repository.findIncidentIntervals(serviceId, windowStart, FIXED_NOW)).thenReturn(incidents);

        ServiceAnalyticsResponse response = analyticsService.getServiceAnalytics(serviceId, "PT4H", null, null, 4);

        assertThat(response.totalChecks()).isEqualTo(6);
        assertThat(response.successChecks()).isEqualTo(4);
        assertThat(response.failureChecks()).isEqualTo(1);
        assertThat(response.timeoutChecks()).isEqualTo(1);
        assertThat(response.uptimePercent()).isEqualTo(66.67);
        assertThat(response.errorRate()).isEqualTo(0.3333);

        // Successful latencies: [100, 200, 300, 400]
        // min=100, max=400, avg=250.0, p50=250.0, p95=385.0, p99=397.0
        assertThat(response.latency().minMs()).isEqualTo(100L);
        assertThat(response.latency().maxMs()).isEqualTo(400L);
        assertThat(response.latency().avgMs()).isEqualTo(250.0);
        assertThat(response.latency().p50Ms()).isEqualTo(250.0);
        assertThat(response.latency().p95Ms()).isEqualTo(385.0);
        assertThat(response.latency().p99Ms()).isEqualTo(397.0);

        assertThat(response.incidents().totalInWindow()).isEqualTo(3);
        assertThat(response.incidents().openCount()).isEqualTo(1);
        assertThat(response.incidents().resolvedInWindow()).isEqualTo(2);
        assertThat(response.incidents().mttrSeconds()).isEqualTo(1800.0);
        assertThat(response.incidents().totalDowntimeSeconds()).isEqualTo(3300L);

        assertThat(response.series()).hasSize(4);
        // Bucket 0: 2/2 success, latencies [100, 200] -> avg 150.0, p95 195.0
        assertThat(response.series().get(0).totalChecks()).isEqualTo(2);
        assertThat(response.series().get(0).successChecks()).isEqualTo(2);
        assertThat(response.series().get(0).uptimePercent()).isEqualTo(100.0);
        assertThat(response.series().get(0).avgLatencyMs()).isEqualTo(150.0);
        assertThat(response.series().get(0).p95LatencyMs()).isEqualTo(195.0);

        // Bucket 1: 0/2 success
        assertThat(response.series().get(1).totalChecks()).isEqualTo(2);
        assertThat(response.series().get(1).successChecks()).isZero();
        assertThat(response.series().get(1).uptimePercent()).isEqualTo(0.0);
        assertThat(response.series().get(1).avgLatencyMs()).isNull();
        assertThat(response.series().get(1).p95LatencyMs()).isNull();

        // Bucket 2: empty
        assertThat(response.series().get(2).totalChecks()).isZero();
        assertThat(response.series().get(2).uptimePercent()).isNull();

        // Bucket 3: 2/2 success (including sample at exact windowEnd), latencies [300, 400] -> avg 350.0, p95 395.0
        assertThat(response.series().get(3).totalChecks()).isEqualTo(2);
        assertThat(response.series().get(3).successChecks()).isEqualTo(2);
        assertThat(response.series().get(3).uptimePercent()).isEqualTo(100.0);
        assertThat(response.series().get(3).avgLatencyMs()).isEqualTo(350.0);
        assertThat(response.series().get(3).p95LatencyMs()).isEqualTo(395.0);

        verify(repository).findHealthCheckSamples(eq(serviceId), eq(windowStart), eq(FIXED_NOW));
    }

    @Test
    @DisplayName("Falls back to Clock.systemUTC() when no clock is provided")
    void constructor_NullClock_FallsBackToSystemUtc() {
        AnalyticsServiceImpl fallbackService = new AnalyticsServiceImpl(repository, (Clock) null);
        when(repository.fetchFleetServiceCounts()).thenReturn(new FleetServiceCounts(0, 0, 0, 0, 0, 0, 0));
        when(repository.fetchFleetIncidentCounts(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new FleetIncidentCounts(0, 0, 0, 0));
        when(repository.fetchFleetNotificationCounts(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new FleetNotificationCounts(0, 0, 0, 0));
        when(repository.fetchFleetCheckCounts(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new FleetCheckCounts(0, 0, 0, 0));

        FleetOverviewResponse response = fallbackService.getFleetOverview();
        assertThat(response.generatedAt()).isNotNull();
    }
}

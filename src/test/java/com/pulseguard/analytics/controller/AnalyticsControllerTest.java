package com.pulseguard.analytics.controller;

import com.pulseguard.analytics.dto.FleetOverviewResponse;
import com.pulseguard.analytics.dto.ServiceAnalyticsResponse;
import com.pulseguard.analytics.service.AnalyticsService;
import com.pulseguard.common.exception.GlobalExceptionHandler;
import com.pulseguard.common.exception.ResourceNotFoundException;
import com.pulseguard.service.model.ServiceStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = AnalyticsController.class)
@Import(GlobalExceptionHandler.class)
class AnalyticsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private AnalyticsService analyticsService;

    @Test
    @DisplayName("GET /api/v1/analytics/overview returns 200 OK with full FleetOverviewResponse JSON contract")
    void getFleetOverview_Returns200() throws Exception {
        Instant now = Instant.parse("2026-06-15T12:00:00Z");
        FleetOverviewResponse overview = new FleetOverviewResponse(
                now,
                new FleetOverviewResponse.ServicesSummary(10, 8, 2, 6, 1, 1, 2),
                new FleetOverviewResponse.IncidentsSummary(3, 2, 1, 5),
                new FleetOverviewResponse.NotificationsSummary(4, 1, 20, 2),
                new FleetOverviewResponse.ChecksSummary(100, 95, 3, 2, 95.0)
        );
        when(analyticsService.getFleetOverview()).thenReturn(overview);

        mockMvc.perform(get("/api/v1/analytics/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generatedAt", is("2026-06-15T12:00:00Z")))
                .andExpect(jsonPath("$.services.total", is(10)))
                .andExpect(jsonPath("$.services.enabled", is(8)))
                .andExpect(jsonPath("$.services.disabled", is(2)))
                .andExpect(jsonPath("$.services.healthy", is(6)))
                .andExpect(jsonPath("$.services.degraded", is(1)))
                .andExpect(jsonPath("$.services.unhealthy", is(1)))
                .andExpect(jsonPath("$.services.unknown", is(2)))
                .andExpect(jsonPath("$.incidents.openTotal", is(3)))
                .andExpect(jsonPath("$.incidents.openCritical", is(2)))
                .andExpect(jsonPath("$.incidents.openWarning", is(1)))
                .andExpect(jsonPath("$.incidents.resolvedLast24h", is(5)))
                .andExpect(jsonPath("$.notifications.pending", is(4)))
                .andExpect(jsonPath("$.notifications.processing", is(1)))
                .andExpect(jsonPath("$.notifications.deliveredLast24h", is(20)))
                .andExpect(jsonPath("$.notifications.dead", is(2)))
                .andExpect(jsonPath("$.checksLast24h.total", is(100)))
                .andExpect(jsonPath("$.checksLast24h.success", is(95)))
                .andExpect(jsonPath("$.checksLast24h.failure", is(3)))
                .andExpect(jsonPath("$.checksLast24h.timeout", is(2)))
                .andExpect(jsonPath("$.checksLast24h.globalUptimePercent", is(95.0)));
    }

    @Test
    @DisplayName("GET /api/v1/analytics/overview serializes null globalUptimePercent when total checks is 0")
    void getFleetOverview_ZeroChecks_NullUptime() throws Exception {
        Instant now = Instant.parse("2026-06-15T12:00:00Z");
        FleetOverviewResponse overview = new FleetOverviewResponse(
                now,
                new FleetOverviewResponse.ServicesSummary(0, 0, 0, 0, 0, 0, 0),
                new FleetOverviewResponse.IncidentsSummary(0, 0, 0, 0),
                new FleetOverviewResponse.NotificationsSummary(0, 0, 0, 0),
                new FleetOverviewResponse.ChecksSummary(0, 0, 0, 0, null)
        );
        when(analyticsService.getFleetOverview()).thenReturn(overview);

        mockMvc.perform(get("/api/v1/analytics/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.checksLast24h.total", is(0)))
                .andExpect(jsonPath("$.checksLast24h.globalUptimePercent", nullValue()));
    }

    @Test
    @DisplayName("GET /api/v1/services/{serviceId}/analytics returns 200 OK with full ServiceAnalyticsResponse contract")
    void getServiceAnalytics_Returns200() throws Exception {
        UUID serviceId = UUID.randomUUID();
        Instant start = Instant.parse("2026-06-14T12:00:00Z");
        Instant end = Instant.parse("2026-06-15T12:00:00Z");

        ServiceAnalyticsResponse analytics = new ServiceAnalyticsResponse(
                serviceId,
                "Checkout API",
                ServiceStatus.HEALTHY,
                true,
                start,
                end,
                20,
                19,
                1,
                0,
                95.0,
                0.05,
                new ServiceAnalyticsResponse.LatencyStats(42L, 110.5, 100.0, 210.25, 250.0, 260L),
                new ServiceAnalyticsResponse.IncidentStats(2, 0, 2, 180.5, 360),
                List.of(new ServiceAnalyticsResponse.TimeSeriesBucket(
                        start, end, 20, 19, 95.0, 110.5, 210.25
                ))
        );

        when(analyticsService.getServiceAnalytics(eq(serviceId), eq("24h"), isNull(), isNull(), eq(1)))
                .thenReturn(analytics);

        mockMvc.perform(get("/api/v1/services/{serviceId}/analytics", serviceId)
                        .param("window", "24h")
                        .param("buckets", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceId", is(serviceId.toString())))
                .andExpect(jsonPath("$.serviceName", is("Checkout API")))
                .andExpect(jsonPath("$.status", is("HEALTHY")))
                .andExpect(jsonPath("$.enabled", is(true)))
                .andExpect(jsonPath("$.windowStart", is("2026-06-14T12:00:00Z")))
                .andExpect(jsonPath("$.windowEnd", is("2026-06-15T12:00:00Z")))
                .andExpect(jsonPath("$.totalChecks", is(20)))
                .andExpect(jsonPath("$.successChecks", is(19)))
                .andExpect(jsonPath("$.failureChecks", is(1)))
                .andExpect(jsonPath("$.timeoutChecks", is(0)))
                .andExpect(jsonPath("$.uptimePercent", is(95.0)))
                .andExpect(jsonPath("$.errorRate", is(0.05)))
                .andExpect(jsonPath("$.latency.minMs", is(42)))
                .andExpect(jsonPath("$.latency.avgMs", is(110.5)))
                .andExpect(jsonPath("$.latency.p50Ms", is(100.0)))
                .andExpect(jsonPath("$.latency.p95Ms", is(210.25)))
                .andExpect(jsonPath("$.latency.p99Ms", is(250.0)))
                .andExpect(jsonPath("$.latency.maxMs", is(260)))
                .andExpect(jsonPath("$.incidents.totalInWindow", is(2)))
                .andExpect(jsonPath("$.incidents.openCount", is(0)))
                .andExpect(jsonPath("$.incidents.resolvedInWindow", is(2)))
                .andExpect(jsonPath("$.incidents.mttrSeconds", is(180.5)))
                .andExpect(jsonPath("$.incidents.totalDowntimeSeconds", is(360)))
                .andExpect(jsonPath("$.series", hasSize(1)))
                .andExpect(jsonPath("$.series[0].bucketStart", is("2026-06-14T12:00:00Z")))
                .andExpect(jsonPath("$.series[0].bucketEnd", is("2026-06-15T12:00:00Z")))
                .andExpect(jsonPath("$.series[0].totalChecks", is(20)))
                .andExpect(jsonPath("$.series[0].successChecks", is(19)))
                .andExpect(jsonPath("$.series[0].uptimePercent", is(95.0)))
                .andExpect(jsonPath("$.series[0].avgLatencyMs", is(110.5)))
                .andExpect(jsonPath("$.series[0].p95LatencyMs", is(210.25)));
    }

    @Test
    @DisplayName("GET /api/v1/services/{serviceId}/analytics forwards custom from and to Instant parameters")
    void getServiceAnalytics_ForwardsFromToParams() throws Exception {
        UUID serviceId = UUID.randomUUID();
        Instant from = Instant.parse("2026-06-10T00:00:00Z");
        Instant to = Instant.parse("2026-06-11T00:00:00Z");

        ServiceAnalyticsResponse empty = new ServiceAnalyticsResponse(
                serviceId, "Search API", ServiceStatus.UNKNOWN, true, from, to,
                0, 0, 0, 0, null, 0.0,
                ServiceAnalyticsResponse.LatencyStats.empty(),
                new ServiceAnalyticsResponse.IncidentStats(0, 0, 0, null, 0),
                List.of()
        );
        when(analyticsService.getServiceAnalytics(eq(serviceId), isNull(), eq(from), eq(to), eq(12)))
                .thenReturn(empty);

        mockMvc.perform(get("/api/v1/services/{serviceId}/analytics", serviceId)
                        .param("from", "2026-06-10T00:00:00Z")
                        .param("to", "2026-06-11T00:00:00Z")
                        .param("buckets", "12"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.uptimePercent", nullValue()))
                .andExpect(jsonPath("$.latency.minMs", nullValue()))
                .andExpect(jsonPath("$.incidents.mttrSeconds", nullValue()));
    }

    @Test
    @DisplayName("GET /api/v1/services/{serviceId}/analytics returns 404 when service does not exist")
    void getServiceAnalytics_NotFound_Returns404() throws Exception {
        UUID serviceId = UUID.randomUUID();
        when(analyticsService.getServiceAnalytics(eq(serviceId), isNull(), isNull(), isNull(), isNull()))
                .thenThrow(new ResourceNotFoundException("Service", serviceId));

        mockMvc.perform(get("/api/v1/services/{serviceId}/analytics", serviceId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status", is(404)))
                .andExpect(jsonPath("$.error", is("Not Found")));
    }

    @Test
    @DisplayName("GET /api/v1/services/{serviceId}/analytics returns 400 on IllegalArgumentException")
    void getServiceAnalytics_InvalidParams_Returns400() throws Exception {
        UUID serviceId = UUID.randomUUID();
        when(analyticsService.getServiceAnalytics(eq(serviceId), eq("999d"), isNull(), isNull(), eq(100)))
                .thenThrow(new IllegalArgumentException("Parameter 'buckets' must be between 1 and 96, got: 100"));

        mockMvc.perform(get("/api/v1/services/{serviceId}/analytics", serviceId)
                        .param("window", "999d")
                        .param("buckets", "100"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status", is(400)))
                .andExpect(jsonPath("$.error", is("Bad Request")));
    }

    @Test
    @DisplayName("GET /api/v1/services/{serviceId}/analytics returns 400 on malformed UUID or Instant")
    void getServiceAnalytics_TypeMismatch_Returns400() throws Exception {
        mockMvc.perform(get("/api/v1/services/not-a-uuid/analytics"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status", is(400)));

        mockMvc.perform(get("/api/v1/services/{serviceId}/analytics", UUID.randomUUID())
                        .param("from", "not-an-instant"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status", is(400)));
    }
}

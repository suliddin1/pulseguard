package com.pulseguard;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulseguard.healthcheck.repository.HealthCheckRepository;
import com.pulseguard.incident.repository.IncidentRepository;
import com.pulseguard.notification.repository.NotificationAttemptRepository;
import com.pulseguard.notification.repository.NotificationOutboxRepository;
import com.pulseguard.security.SecurityHeadersFilter;
import com.pulseguard.service.repository.ServiceRepository;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
@ActiveProfiles("test")
class FullPlatformIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ServiceRepository serviceRepository;

    @Autowired
    private HealthCheckRepository healthCheckRepository;

    @Autowired
    private IncidentRepository incidentRepository;

    @Autowired
    private NotificationOutboxRepository outboxRepository;

    @Autowired
    private NotificationAttemptRepository attemptRepository;

    private HttpServer targetServer;

    @BeforeEach
    void setUp() {
        cleanDatabase();
    }

    @AfterEach
    void tearDown() {
        if (targetServer != null) {
            targetServer.stop(0);
            targetServer = null;
        }
        cleanDatabase();
    }

    private void cleanDatabase() {
        attemptRepository.deleteAll();
        outboxRepository.deleteAll();
        incidentRepository.deleteAll();
        healthCheckRepository.deleteAll();
        serviceRepository.deleteAll();
    }

    @Test
    @DisplayName("End-to-end: register service, execute real HTTP health check, and verify overview and service analytics")
    void serviceRegistrationHealthCheckAndAnalyticsEndToEnd() throws Exception {
        targetServer = startLocalHealthyServer();
        int port = targetServer.getAddress().getPort();
        String targetUrl = "http://127.0.0.1:" + port + "/health";

        String createPayload = objectMapper.writeValueAsString(Map.of(
                "name", "Checkout Platform API",
                "description", "End-to-end integration test target",
                "url", targetUrl,
                "checkIntervalSeconds", 30,
                "timeoutMs", 3000
        ));

        // 1. Register monitored service
        MvcResult createResult = mockMvc.perform(post("/api/v1/services")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id", notNullValue()))
                .andExpect(jsonPath("$.name", is("Checkout Platform API")))
                .andExpect(jsonPath("$.status", is("UNKNOWN")))
                .andReturn();

        String serviceId = objectMapper.readTree(createResult.getResponse().getContentAsString())
                .get("id")
                .asText();

        // 2. Execute manual health check against the local JDK HttpServer
        mockMvc.perform(post("/api/v1/services/{id}/checks", serviceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceId", is(serviceId)))
                .andExpect(jsonPath("$.result", is("SUCCESS")))
                .andExpect(jsonPath("$.httpStatusCode", is(200)))
                .andExpect(jsonPath("$.responseTimeMs", greaterThanOrEqualTo(0)));

        // 3. Verify GET /api/v1/analytics/overview reflects the registered service and check
        mockMvc.perform(get("/api/v1/analytics/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generatedAt", notNullValue()))
                .andExpect(jsonPath("$.services.total", is(1)))
                .andExpect(jsonPath("$.services.enabled", is(1)))
                .andExpect(jsonPath("$.services.disabled", is(0)))
                .andExpect(jsonPath("$.services.healthy", is(1)))
                .andExpect(jsonPath("$.services.unhealthy", is(0)))
                .andExpect(jsonPath("$.checksLast24h.total", is(1)))
                .andExpect(jsonPath("$.checksLast24h.success", is(1)))
                .andExpect(jsonPath("$.checksLast24h.failure", is(0)))
                .andExpect(jsonPath("$.checksLast24h.timeout", is(0)))
                .andExpect(jsonPath("$.checksLast24h.globalUptimePercent", is(100.0)));

        // 4. Verify GET /api/v1/services/{id}/analytics?window=24h reflects the check and latency percentiles
        mockMvc.perform(get("/api/v1/services/{id}/analytics", serviceId)
                        .param("window", "24h"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serviceId", is(serviceId)))
                .andExpect(jsonPath("$.serviceName", is("Checkout Platform API")))
                .andExpect(jsonPath("$.status", is("HEALTHY")))
                .andExpect(jsonPath("$.enabled", is(true)))
                .andExpect(jsonPath("$.totalChecks", is(1)))
                .andExpect(jsonPath("$.successChecks", is(1)))
                .andExpect(jsonPath("$.failureChecks", is(0)))
                .andExpect(jsonPath("$.timeoutChecks", is(0)))
                .andExpect(jsonPath("$.uptimePercent", is(100.0)))
                .andExpect(jsonPath("$.errorRate", is(0.0)))
                .andExpect(jsonPath("$.latency.minMs", greaterThanOrEqualTo(0)))
                .andExpect(jsonPath("$.latency.avgMs", greaterThanOrEqualTo(0.0)))
                .andExpect(jsonPath("$.latency.p50Ms", greaterThanOrEqualTo(0.0)))
                .andExpect(jsonPath("$.latency.p95Ms", greaterThanOrEqualTo(0.0)))
                .andExpect(jsonPath("$.latency.p99Ms", greaterThanOrEqualTo(0.0)))
                .andExpect(jsonPath("$.latency.maxMs", greaterThanOrEqualTo(0)))
                .andExpect(jsonPath("$.series", hasSize(24)));
    }

    @Test
    @DisplayName("GET / and GET /index.html serve the dashboard with strict CSP and X-Content-Type-Options: nosniff")
    void dashboardServesHtmlWithStrictSecurityHeaders() throws Exception {
        MvcResult rootResult = mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(header().string(
                        SecurityHeadersFilter.HEADER_CONTENT_SECURITY_POLICY,
                        SecurityHeadersFilter.STRICT_CONTENT_SECURITY_POLICY))
                .andExpect(header().string(
                        SecurityHeadersFilter.HEADER_X_CONTENT_TYPE_OPTIONS,
                        SecurityHeadersFilter.VALUE_X_CONTENT_TYPE_OPTIONS))
                .andExpect(header().string(
                        SecurityHeadersFilter.HEADER_X_FRAME_OPTIONS,
                        SecurityHeadersFilter.VALUE_X_FRAME_OPTIONS))
                .andReturn();

        String forwardedUrl = rootResult.getResponse().getForwardedUrl();
        String rootBody = rootResult.getResponse().getContentAsString();
        assertThat(forwardedUrl != null || rootBody.contains("PulseGuard")).isTrue();
        if (forwardedUrl != null) {
            assertThat(forwardedUrl).contains("index.html");
        }

        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("PulseGuard")))
                .andExpect(header().string(
                        SecurityHeadersFilter.HEADER_CONTENT_SECURITY_POLICY,
                        SecurityHeadersFilter.STRICT_CONTENT_SECURITY_POLICY))
                .andExpect(header().string(
                        SecurityHeadersFilter.HEADER_X_CONTENT_TYPE_OPTIONS,
                        SecurityHeadersFilter.VALUE_X_CONTENT_TYPE_OPTIONS));
    }

    @Test
    @DisplayName("GET /v3/api-docs returns valid OpenAPI JSON documenting analytics, stream, and notification retry routes")
    void openApiDocsExposeAllIntegratedPlatformEndpoints() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn();

        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(root.path("openapi").asText()).startsWith("3.");
        assertThat(root.path("info").path("title").asText()).isEqualTo("PulseGuard API");

        JsonNode paths = root.path("paths");
        assertThat(paths.has("/api/v1/analytics/overview")).isTrue();
        assertThat(paths.path("/api/v1/analytics/overview").has("get")).isTrue();

        assertThat(paths.has("/api/v1/services/{serviceId}/analytics")).isTrue();
        assertThat(paths.path("/api/v1/services/{serviceId}/analytics").has("get")).isTrue();

        assertThat(paths.has("/api/v1/stream/events")).isTrue();
        assertThat(paths.path("/api/v1/stream/events").has("get")).isTrue();

        assertThat(paths.has("/api/v1/notifications/{id}/retry")).isTrue();
        assertThat(paths.path("/api/v1/notifications/{id}/retry").has("post")).isTrue();
    }

    @Test
    @DisplayName("GET /actuator/prometheus returns 200 OK with Prometheus exposition including pulseguard_ metrics")
    void actuatorPrometheusExposesPulseGuardMetrics() throws Exception {
        MvcResult result = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("# TYPE")))
                .andExpect(content().string(containsString("pulseguard_")))
                .andReturn();

        String contentType = result.getResponse().getContentType();
        assertThat(contentType).isNotNull();
        assertThat(contentType).contains("text/plain");
    }

    @Test
    @DisplayName("GET /api/v1/stream/events opens a text/event-stream connection with initial connected event")
    void realtimeStreamReturnsTextEventStream() throws Exception {
        MvcResult mvcResult = mockMvc.perform(get("/api/v1/stream/events")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andExpect(status().isOk())
                .andExpect(header().string("X-Accel-Buffering", "no"))
                .andExpect(header().string(
                        SecurityHeadersFilter.HEADER_X_CONTENT_TYPE_OPTIONS,
                        SecurityHeadersFilter.VALUE_X_CONTENT_TYPE_OPTIONS))
                .andReturn();

        try {
            String contentType = mvcResult.getResponse().getContentType();
            assertThat(contentType).isNotNull();
            assertThat(contentType).startsWith(MediaType.TEXT_EVENT_STREAM_VALUE);
            assertThat(mvcResult.getResponse().getContentAsString()).contains("event:connected");
        } finally {
            if (mvcResult.getRequest().isAsyncStarted() && mvcResult.getRequest().getAsyncContext() != null) {
                mvcResult.getRequest().getAsyncContext().complete();
            }
        }
    }

    private HttpServer startLocalHealthyServer() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", exchange -> {
            byte[] body = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }
}

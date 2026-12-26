package com.pulseguard.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.healthcheck.prober.HttpHealthProber;
import com.pulseguard.healthcheck.prober.ProbeResult;
import com.pulseguard.healthcheck.repository.HealthCheckRepository;
import com.pulseguard.healthcheck.service.HealthCheckExecutionService;
import com.pulseguard.incident.repository.IncidentRepository;
import com.pulseguard.realtime.metrics.RealtimeMetrics;
import com.pulseguard.realtime.service.SseEventStreamService;
import com.pulseguard.service.dto.CreateServiceRequest;
import com.pulseguard.service.dto.ServiceResponse;
import com.pulseguard.service.repository.ServiceRepository;
import com.pulseguard.service.service.ServiceManagementService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RealtimeEventStreamIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private ServiceManagementService serviceManagementService;

    @Autowired
    private HealthCheckExecutionService healthCheckExecutionService;

    @Autowired
    private SseEventStreamService sseEventStreamService;

    @Autowired
    private ServiceRepository serviceRepository;

    @Autowired
    private HealthCheckRepository healthCheckRepository;

    @Autowired
    private IncidentRepository incidentRepository;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private HttpHealthProber httpHealthProber;

    private ExecutorService readerExecutor;
    private InputStream sseInputStream;

    @BeforeEach
    void setUp() {
        incidentRepository.deleteAll();
        healthCheckRepository.deleteAll();
        serviceRepository.deleteAll();
        readerExecutor = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (sseInputStream != null) {
            sseInputStream.close();
        }
        if (readerExecutor != null) {
            readerExecutor.shutdownNow();
        }
        incidentRepository.deleteAll();
        healthCheckRepository.deleteAll();
        serviceRepository.deleteAll();
    }

    @Test
    @DisplayName("End-to-end SSE stream delivers connected, health_check, and incident OPENED/OCCURRENCE/RESOLVED events")
    void endToEndSseEventStreaming() throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/v1/stream/events"))
                .header("Accept", "text/event-stream")
                .GET()
                .build();

        HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");

        sseInputStream = response.body();
        BlockingQueue<SseFrame> received = new LinkedBlockingQueue<>();

        readerExecutor.submit(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(sseInputStream, StandardCharsets.UTF_8))) {
                String currentEvent = null;
                StringBuilder currentData = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("event:")) {
                        currentEvent = line.substring("event:".length()).trim();
                    } else if (line.startsWith("data:")) {
                        if (!currentData.isEmpty()) {
                            currentData.append('\n');
                        }
                        currentData.append(line.substring("data:".length()).trim());
                    } else if (line.isEmpty() && currentEvent != null) {
                        received.offer(new SseFrame(currentEvent, currentData.toString()));
                        currentEvent = null;
                        currentData.setLength(0);
                    }
                }
            } catch (Exception ignored) {
                // Stream closed in tearDown
            }
        });

        // 1. Verify immediate connected event
        SseFrame connected = received.poll(5, TimeUnit.SECONDS);
        assertThat(connected).isNotNull();
        assertThat(connected.event()).isEqualTo("connected");
        JsonNode connectedJson = objectMapper.readTree(connected.data());
        assertThat(connectedJson.get("connectedAt").asText()).isNotBlank();
        assertThat(connectedJson.get("activeSubscribers").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(meterRegistry.get(RealtimeMetrics.ACTIVE_SUBSCRIBERS_GAUGE).gauge().value())
                .isGreaterThanOrEqualTo(1.0);

        // 2. Register service and run successful health check
        ServiceResponse created = serviceManagementService.createService(new CreateServiceRequest(
                "Billing API",
                "Invoice processing",
                "https://billing.example.com/health",
                30,
                3000
        ));
        UUID serviceId = created.id();

        when(httpHealthProber.probe(anyString(), anyInt()))
                .thenReturn(ProbeResult.success(42L, 200));

        healthCheckExecutionService.executeHealthCheck(serviceId);

        SseFrame hcFrame = pollEvent(received, "health_check");
        JsonNode hcJson = objectMapper.readTree(hcFrame.data());
        assertThat(hcJson.get("serviceId").asText()).isEqualTo(serviceId.toString());
        assertThat(hcJson.get("serviceName").asText()).isEqualTo("Billing API");
        assertThat(hcJson.get("serviceStatus").asText()).isEqualTo("HEALTHY");
        assertThat(hcJson.get("result").asText()).isEqualTo("SUCCESS");
        assertThat(hcJson.get("responseTimeMs").asLong()).isEqualTo(42L);
        assertThat(hcJson.get("httpStatusCode").asInt()).isEqualTo(200);
        assertThat(hcJson.get("checkedAt").asText()).isNotBlank();

        // 3. Trigger 3 consecutive failures -> incident OPENED
        when(httpHealthProber.probe(anyString(), anyInt()))
                .thenReturn(ProbeResult.failure(180L, 503, "Service Unavailable"));

        healthCheckExecutionService.executeHealthCheck(serviceId);
        healthCheckExecutionService.executeHealthCheck(serviceId);
        healthCheckExecutionService.executeHealthCheck(serviceId);

        SseFrame openedIncident = pollEvent(received, "incident");
        JsonNode openedJson = objectMapper.readTree(openedIncident.data());
        assertThat(openedJson.get("action").asText()).isEqualTo("OPENED");
        assertThat(openedJson.get("serviceId").asText()).isEqualTo(serviceId.toString());
        assertThat(openedJson.get("serviceName").asText()).isEqualTo("Billing API");
        assertThat(openedJson.get("incidentType").asText()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(openedJson.get("severity").asText()).isEqualTo("CRITICAL");
        assertThat(openedJson.get("status").asText()).isEqualTo("OPEN");
        assertThat(openedJson.get("occurrenceCount").asLong()).isEqualTo(3L);
        assertThat(openedJson.get("occurredAt").asText()).isNotBlank();

        // 4. Fourth failure -> incident OCCURRENCE
        healthCheckExecutionService.executeHealthCheck(serviceId);
        SseFrame occurrenceIncident = pollEvent(received, "incident");
        JsonNode occurrenceJson = objectMapper.readTree(occurrenceIncident.data());
        assertThat(occurrenceJson.get("action").asText()).isEqualTo("OCCURRENCE");
        assertThat(occurrenceJson.get("occurrenceCount").asLong()).isEqualTo(4L);

        // 5. Recovery success -> incident RESOLVED
        when(httpHealthProber.probe(anyString(), anyInt()))
                .thenReturn(ProbeResult.success(35L, 200));
        healthCheckExecutionService.executeHealthCheck(serviceId);

        SseFrame resolvedIncident = pollEvent(received, "incident");
        JsonNode resolvedJson = objectMapper.readTree(resolvedIncident.data());
        assertThat(resolvedJson.get("action").asText()).isEqualTo("RESOLVED");
        assertThat(resolvedJson.get("status").asText()).isEqualTo("RESOLVED");

        // 6. Heartbeat can also be received cleanly
        sseEventStreamService.sendHeartbeat();
        SseFrame heartbeat = pollEvent(received, "heartbeat");
        JsonNode hbJson = objectMapper.readTree(heartbeat.data());
        assertThat(hbJson.get("timestamp").asText()).isNotBlank();
    }

    private SseFrame pollEvent(BlockingQueue<SseFrame> queue, String expectedEvent) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            long remaining = deadline - System.currentTimeMillis();
            SseFrame frame = queue.poll(Math.max(10L, remaining), TimeUnit.MILLISECONDS);
            if (frame != null && expectedEvent.equals(frame.event())) {
                return frame;
            }
        }
        throw new AssertionError("Timed out waiting for SSE event '" + expectedEvent + "'");
    }

    private record SseFrame(String event, String data) {
    }
}

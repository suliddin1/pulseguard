package com.pulseguard.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "pulseguard.security.api-key.enabled=true",
        "pulseguard.security.api-key.value=integration-test-secret-key-9876543210",
        "pulseguard.security.cors.allowed-origins=https://ops.pulseguard.example"
})
class SecurityEnabledIntegrationTest {

    private static final String VALID_KEY = "integration-test-secret-key-9876543210";

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("GET /api/v1/services without API key returns 401 JSON ErrorResponse and WWW-Authenticate")
    void protectedApi_MissingKey_Returns401() throws Exception {
        mockMvc.perform(get("/api/v1/services"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"PulseGuard\""))
                .andExpect(jsonPath("$.timestamp").isNotEmpty())
                .andExpect(jsonPath("$.status", is(401)))
                .andExpect(jsonPath("$.error", is("Unauthorized")))
                .andExpect(jsonPath("$.message", is("Missing or invalid API key")))
                .andExpect(jsonPath("$.path", is("/api/v1/services")));
    }

    @Test
    @DisplayName("GET /api/v1/services with API key in query parameter is rejected with 401")
    void protectedApi_QueryParamKey_Returns401() throws Exception {
        mockMvc.perform(get("/api/v1/services").queryParam("api_key", VALID_KEY))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("GET /api/v1/services with invalid X-API-Key returns 401")
    void protectedApi_InvalidKey_Returns401() throws Exception {
        mockMvc.perform(get("/api/v1/services")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, "wrong-secret-key-000000000000"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("GET /api/v1/services with valid X-API-Key returns 200 OK and security headers")
    void protectedApi_ValidXApiKey_Returns200() throws Exception {
        mockMvc.perform(get("/api/v1/services")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, VALID_KEY))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Content-Security-Policy",
                        SecurityHeadersFilter.STRICT_CONTENT_SECURITY_POLICY));
    }

    @Test
    @DisplayName("GET /api/v1/services with valid Authorization Bearer token returns 200 OK")
    void protectedApi_ValidBearer_Returns200() throws Exception {
        mockMvc.perform(get("/api/v1/services")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + VALID_KEY))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("GET /actuator/prometheus requires API key when auth is enabled")
    void actuatorPrometheus_ProtectedByApiKey() throws Exception {
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/actuator/prometheus")
                        .header(ApiKeyAuthFilter.API_KEY_HEADER, VALID_KEY))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("# TYPE")));
    }

    @Test
    @DisplayName("GET /actuator/metrics requires API key when auth is enabled")
    void actuatorMetrics_ProtectedByApiKey() throws Exception {
        mockMvc.perform(get("/actuator/metrics"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/actuator/metrics")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + VALID_KEY))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Public endpoints (/actuator/health, /actuator/info, /v3/api-docs, /swagger-ui) remain accessible without API key")
    void publicEndpoints_RemainAccessibleWithoutApiKey() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/actuator/info"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title", is("PulseGuard API")));

        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("Content-Security-Policy"));
    }

    @Test
    @DisplayName("CORS preflight succeeds for configured origin and rejects unconfigured origin without allowing credentials")
    void corsPreflight_RespectsAllowedOrigins() throws Exception {
        mockMvc.perform(options("/api/v1/services")
                        .header(HttpHeaders.ORIGIN, "https://ops.pulseguard.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "X-API-Key"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://ops.pulseguard.example"))
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS));

        mockMvc.perform(options("/api/v1/services")
                        .header(HttpHeaders.ORIGIN, "https://evil.example.com")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isForbidden());
    }
}

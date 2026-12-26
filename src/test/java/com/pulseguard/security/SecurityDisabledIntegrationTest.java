package com.pulseguard.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureObservability
@ActiveProfiles("test")
class SecurityDisabledIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("API endpoints succeed without API key when auth is disabled and include security headers")
    void apiEndpoints_OpenWhenAuthDisabled_WithSecurityHeaders() throws Exception {
        mockMvc.perform(get("/api/v1/services"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("Permissions-Policy", "geolocation=(), microphone=(), camera=()"))
                .andExpect(header().string("Content-Security-Policy",
                        SecurityHeadersFilter.STRICT_CONTENT_SECURITY_POLICY));
    }

    @Test
    @DisplayName("GET /v3/api-docs returns PulseGuard OpenAPI specification with ApiKeyAuth and BearerAuth")
    void openApiDocs_AvailableWithSecuritySchemes() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title", is("PulseGuard API")))
                .andExpect(jsonPath("$.info.version", is("1.0.0")))
                .andExpect(jsonPath("$.components.securitySchemes.ApiKeyAuth.type", is("apiKey")))
                .andExpect(jsonPath("$.components.securitySchemes.ApiKeyAuth.in", is("header")))
                .andExpect(jsonPath("$.components.securitySchemes.ApiKeyAuth.name", is("X-API-Key")))
                .andExpect(jsonPath("$.components.securitySchemes.BearerAuth.type", is("http")))
                .andExpect(jsonPath("$.components.securitySchemes.BearerAuth.scheme", is("bearer")));
    }

    @Test
    @DisplayName("GET /swagger-ui/index.html renders cleanly without strict CSP while keeping frame/content headers")
    void swaggerUi_OmitsStrictCsp() throws Exception {
        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().doesNotExist("Content-Security-Policy"));
    }

    @Test
    @DisplayName("GET /actuator/prometheus exposes Prometheus metrics")
    void actuatorPrometheus_ExposesMetrics() throws Exception {
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("# TYPE")));
    }

    @Test
    @DisplayName("GET /actuator/health and /actuator/info return 200 OK")
    void actuatorHealthAndInfo_Return200() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/actuator/info"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("CORS headers are not emitted when allowedOrigins is empty")
    void corsDisabledByDefault() throws Exception {
        mockMvc.perform(get("/api/v1/services")
                        .header(HttpHeaders.ORIGIN, "https://untrusted.example.com"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }
}

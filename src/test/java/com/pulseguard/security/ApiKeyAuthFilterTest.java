package com.pulseguard.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ApiKeyAuthFilterTest {

    private static final String VALID_KEY = "pg-test-secret-key-0123456789abcdef";

    private ObjectMapper objectMapper;
    private SecurityProperties securityProperties;
    private ApiKeyAuthFilter filter;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        securityProperties = new SecurityProperties();
        securityProperties.getApiKey().setEnabled(true);
        securityProperties.getApiKey().setValue(VALID_KEY);

        filter = new ApiKeyAuthFilter(securityProperties, objectMapper);
    }

    @Test
    @DisplayName("Disabled API key auth passes all requests through without credentials")
    void disabledAuth_PassesThrough() throws Exception {
        securityProperties.getApiKey().setEnabled(false);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/services");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Valid X-API-Key header grants access to protected API endpoint")
    void validXApiKeyHeader_AllowsAccess() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/services");
        request.addHeader(ApiKeyAuthFilter.API_KEY_HEADER, VALID_KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Valid Authorization Bearer header grants access to protected API endpoint")
    void validBearerHeader_AllowsAccess() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/analytics/overview");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + VALID_KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Case-insensitive bearer scheme grants access")
    void lowercaseBearerHeader_AllowsAccess() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader(HttpHeaders.AUTHORIZATION, "bearer " + VALID_KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Missing API key returns 401 JSON matching ErrorResponse schema and WWW-Authenticate header")
    void missingKey_Returns401ErrorResponse() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/services");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getHeader(HttpHeaders.WWW_AUTHENTICATE))
                .isEqualTo("Bearer realm=\"PulseGuard\"");

        JsonNode body = objectMapper.readTree(response.getContentAsString());
        assertThat(body.hasNonNull("timestamp")).isTrue();
        assertThat(body.get("status").asInt()).isEqualTo(401);
        assertThat(body.get("error").asText()).isEqualTo("Unauthorized");
        assertThat(body.get("message").asText()).isEqualTo("Missing or invalid API key");
        assertThat(body.get("path").asText()).isEqualTo("/api/v1/services");
        assertThat(body.has("validationErrors")).isFalse();
    }

    @Test
    @DisplayName("Invalid X-API-Key header returns 401")
    void invalidXApiKeyHeader_Returns401() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/services");
        request.addHeader(ApiKeyAuthFilter.API_KEY_HEADER, "wrong-api-key-value-1234567890");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("Invalid Authorization Bearer header returns 401")
    void invalidBearerHeader_Returns401() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/incidents");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer wrong-token-0000000000");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("Non-Bearer Authorization scheme is rejected with 401")
    void nonBearerAuthScheme_Returns401() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/services");
        request.addHeader(HttpHeaders.AUTHORIZATION, "Basic " + VALID_KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("API key passed in URL query parameters is NEVER accepted")
    void queryParamApiKey_NeverAccepted() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/services");
        request.addParameter("api_key", VALID_KEY);
        request.addParameter("apiKey", VALID_KEY);
        request.addParameter("key", VALID_KEY);
        request.addParameter("token", VALID_KEY);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/actuator/health",
            "/actuator/health/liveness",
            "/actuator/health/readiness",
            "/actuator/info",
            "/",
            "/index.html",
            "/styles.css",
            "/app.js",
            "/favicon.svg",
            "/swagger-ui.html",
            "/swagger-ui/index.html",
            "/swagger-ui/swagger-ui.css",
            "/v3/api-docs",
            "/v3/api-docs/swagger-config"
    })
    @DisplayName("Public paths bypass API key enforcement")
    void publicPaths_BypassAuthentication(String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/services",
            "/api/v1/analytics/overview",
            "/api/v1/stream/events",
            "/actuator/prometheus",
            "/actuator/metrics",
            "/actuator/metrics/jvm.memory.used",
            "/actuator/healthcheck",
            "//api/v1/services",
            "/api/v1;jsessionid=abc/services",
            "/actuator/health/../prometheus",
            "/actuator/health/%2e%2e/prometheus",
            "/actuator/health;foo=bar/../prometheus",
            "/%2e%2e/api/v1/services"
    })
    @DisplayName("Protected paths and traversal bypass attempts require API key authentication")
    void protectedAndTraversalPaths_RequireAuthentication(String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("CORS preflight OPTIONS is rejected when CORS allowed origins is empty")
    void corsPreflight_WhenCorsNotConfigured_Returns401() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/api/v1/services");
        request.addHeader(HttpHeaders.ORIGIN, "https://ops.example.com");
        request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("CORS preflight OPTIONS passes through to Spring MVC CORS handler when CORS origins are configured")
    void corsPreflight_WhenCorsConfigured_PassesThrough() throws Exception {
        securityProperties.getCors().setAllowedOrigins(List.of("https://ops.example.com"));

        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/api/v1/services");
        request.addHeader(HttpHeaders.ORIGIN, "https://ops.example.com");
        request.addHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
    }
}

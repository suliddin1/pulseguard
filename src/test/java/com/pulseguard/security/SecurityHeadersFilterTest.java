package com.pulseguard.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class SecurityHeadersFilterTest {

    private static final String EXPECTED_CSP =
            "default-src 'self'; "
                    + "script-src 'self'; "
                    + "style-src 'self' https://fonts.googleapis.com; "
                    + "font-src 'self' https://fonts.gstatic.com; "
                    + "img-src 'self' data:; "
                    + "connect-src 'self'; "
                    + "frame-ancestors 'none'; "
                    + "base-uri 'self'; "
                    + "form-action 'self'";

    private SecurityProperties securityProperties;
    private SecurityHeadersFilter filter;

    @BeforeEach
    void setUp() {
        securityProperties = new SecurityProperties();
        filter = new SecurityHeadersFilter(securityProperties);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/index.html", "/api/v1/services", "/v3/api-docs", "/actuator/health"})
    @DisplayName("Adds all security headers and strict CSP on non-Swagger paths")
    void nonSwaggerPaths_IncludeAllSecurityHeadersAndStrictCsp(String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(response.getHeader("Permissions-Policy"))
                .isEqualTo("geolocation=(), microphone=(), camera=()");
        assertThat(response.getHeader("Content-Security-Policy")).isEqualTo(EXPECTED_CSP);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/swagger-ui.html", "/swagger-ui", "/swagger-ui/index.html", "/swagger-ui/swagger-ui-bundle.js"})
    @DisplayName("Skips strict CSP on Swagger UI paths while retaining non-CSP security headers")
    void swaggerUiPaths_SkipStrictCspOnly(String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        assertThat(response.getHeader("Permissions-Policy"))
                .isEqualTo("geolocation=(), microphone=(), camera=()");
        assertThat(response.getHeader("Content-Security-Policy")).isNull();
    }

    @Test
    @DisplayName("Path traversal starting with /swagger-ui still receives strict CSP")
    void swaggerUiTraversal_StillReceivesStrictCsp() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/swagger-ui/../index.html");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader("Content-Security-Policy")).isEqualTo(EXPECTED_CSP);
    }

    @Test
    @DisplayName("Disabling headers skips all security headers")
    void headersDisabled_AddsNoHeaders() throws Exception {
        securityProperties.getHeaders().setEnabled(false);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/services");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getHeader("X-Content-Type-Options")).isNull();
        assertThat(response.getHeader("X-Frame-Options")).isNull();
        assertThat(response.getHeader("Referrer-Policy")).isNull();
        assertThat(response.getHeader("Permissions-Policy")).isNull();
        assertThat(response.getHeader("Content-Security-Policy")).isNull();
    }
}

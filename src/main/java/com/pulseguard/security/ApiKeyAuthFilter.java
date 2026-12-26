package com.pulseguard.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pulseguard.common.exception.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Enforces API key authentication on protected API and actuator endpoints when
 * {@code pulseguard.security.api-key.enabled=true}.
 *
 * <p>Accepts credentials strictly via the {@code X-API-Key} header or the
 * {@code Authorization: Bearer <key>} header (never URL query parameters) and
 * compares keys using constant-time byte equality.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyAuthFilter.class);

    public static final String API_KEY_HEADER = "X-API-Key";
    public static final String WWW_AUTHENTICATE_VALUE = "Bearer realm=\"PulseGuard\"";
    public static final String UNAUTHORIZED_MESSAGE = "Missing or invalid API key";

    private static final String BEARER_PREFIX = "Bearer ";

    private static final List<String> PROTECTED_PATH_PATTERNS = List.of(
            "/api/v1/**",
            "/actuator/**"
    );

    private static final List<String> PUBLIC_PATH_PATTERNS = List.of(
            "/actuator/health",
            "/actuator/health/**",
            "/actuator/info",
            "/",
            "/index.html",
            "/styles.css",
            "/app.js",
            "/favicon.svg",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**"
    );

    private final SecurityProperties securityProperties;
    private final ObjectMapper objectMapper;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public ApiKeyAuthFilter(SecurityProperties securityProperties, ObjectMapper objectMapper) {
        this.securityProperties = securityProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!securityProperties.getApiKey().isEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }

        if (!requiresAuthentication(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        if (!securityProperties.getCors().getNormalizedAllowedOrigins().isEmpty()
                && CorsUtils.isPreFlightRequest(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        String providedKey = extractApiKeyFromHeaders(request);
        if (!isValidApiKey(providedKey)) {
            log.warn("Rejected unauthorized request to [{}] {}", request.getMethod(), request.getRequestURI());
            writeUnauthorizedResponse(request, response);
            return;
        }

        filterChain.doFilter(request, response);
    }

    private boolean requiresAuthentication(HttpServletRequest request) {
        String rawPath = RequestPathNormalizer.extractRawPath(request);
        String normalizedPath = RequestPathNormalizer.normalize(rawPath);

        if (RequestPathNormalizer.hasSuspiciousTraversalOrEncoding(rawPath)) {
            String decodedNormalized = RequestPathNormalizer.normalizePercentDecodedSeparators(rawPath);
            return matchesAny(rawPath, PROTECTED_PATH_PATTERNS)
                    || matchesAny(normalizedPath, PROTECTED_PATH_PATTERNS)
                    || matchesAny(decodedNormalized, PROTECTED_PATH_PATTERNS);
        }

        if (matchesAny(normalizedPath, PUBLIC_PATH_PATTERNS)) {
            return false;
        }

        return matchesAny(normalizedPath, PROTECTED_PATH_PATTERNS);
    }

    private boolean matchesAny(String path, List<String> patterns) {
        for (String pattern : patterns) {
            if (pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    private String extractApiKeyFromHeaders(HttpServletRequest request) {
        String apiKeyHeader = request.getHeader(API_KEY_HEADER);
        if (apiKeyHeader != null && !apiKeyHeader.isBlank()) {
            return apiKeyHeader;
        }

        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader != null
                && authHeader.length() > BEARER_PREFIX.length()
                && authHeader.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            String token = authHeader.substring(BEARER_PREFIX.length()).trim();
            if (!token.isEmpty()) {
                return token;
            }
        }

        return null;
    }

    private boolean isValidApiKey(String providedKey) {
        if (providedKey == null || providedKey.isEmpty()) {
            return false;
        }
        String expectedKey = securityProperties.getApiKey().getValue();
        if (expectedKey == null || expectedKey.isBlank()) {
            return false;
        }
        byte[] providedBytes = providedKey.getBytes(StandardCharsets.UTF_8);
        byte[] expectedBytes = expectedKey.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(providedBytes, expectedBytes);
    }

    private void writeUnauthorizedResponse(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, WWW_AUTHENTICATE_VALUE);
        response.setHeader("X-Content-Type-Options", "nosniff");

        ErrorResponse errorResponse = ErrorResponse.of(
                HttpStatus.UNAUTHORIZED.value(),
                HttpStatus.UNAUTHORIZED.getReasonPhrase(),
                UNAUTHORIZED_MESSAGE,
                request.getRequestURI()
        );
        objectMapper.writeValue(response.getWriter(), errorResponse);
    }
}

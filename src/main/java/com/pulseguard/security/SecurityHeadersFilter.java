package com.pulseguard.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Adds defensive HTTP security headers to responses when {@code pulseguard.security.headers.enabled=true}.
 * Applies a strict Content-Security-Policy on all non-Swagger UI routes.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class SecurityHeadersFilter extends OncePerRequestFilter {

    public static final String HEADER_X_CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";
    public static final String HEADER_X_FRAME_OPTIONS = "X-Frame-Options";
    public static final String HEADER_REFERRER_POLICY = "Referrer-Policy";
    public static final String HEADER_PERMISSIONS_POLICY = "Permissions-Policy";
    public static final String HEADER_CONTENT_SECURITY_POLICY = "Content-Security-Policy";

    public static final String VALUE_X_CONTENT_TYPE_OPTIONS = "nosniff";
    public static final String VALUE_X_FRAME_OPTIONS = "DENY";
    public static final String VALUE_REFERRER_POLICY = "no-referrer";
    public static final String VALUE_PERMISSIONS_POLICY = "geolocation=(), microphone=(), camera=()";
    public static final String STRICT_CONTENT_SECURITY_POLICY =
            "default-src 'self'; "
                    + "script-src 'self'; "
                    + "style-src 'self' https://fonts.googleapis.com; "
                    + "font-src 'self' https://fonts.gstatic.com; "
                    + "img-src 'self' data:; "
                    + "connect-src 'self'; "
                    + "frame-ancestors 'none'; "
                    + "base-uri 'self'; "
                    + "form-action 'self'";

    private final SecurityProperties securityProperties;

    public SecurityHeadersFilter(SecurityProperties securityProperties) {
        this.securityProperties = securityProperties;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (securityProperties.getHeaders().isEnabled()) {
            response.setHeader(HEADER_X_CONTENT_TYPE_OPTIONS, VALUE_X_CONTENT_TYPE_OPTIONS);
            response.setHeader(HEADER_X_FRAME_OPTIONS, VALUE_X_FRAME_OPTIONS);
            response.setHeader(HEADER_REFERRER_POLICY, VALUE_REFERRER_POLICY);
            response.setHeader(HEADER_PERMISSIONS_POLICY, VALUE_PERMISSIONS_POLICY);

            if (!isSwaggerUiPath(request)) {
                response.setHeader(HEADER_CONTENT_SECURITY_POLICY, STRICT_CONTENT_SECURITY_POLICY);
            }
        }

        filterChain.doFilter(request, response);
    }

    private boolean isSwaggerUiPath(HttpServletRequest request) {
        String rawPath = RequestPathNormalizer.extractRawPath(request);
        if (RequestPathNormalizer.hasSuspiciousTraversalOrEncoding(rawPath)) {
            return false;
        }
        String normalizedPath = RequestPathNormalizer.normalize(rawPath);
        return "/swagger-ui.html".equals(normalizedPath)
                || "/swagger-ui".equals(normalizedPath)
                || normalizedPath.startsWith("/swagger-ui/");
    }
}

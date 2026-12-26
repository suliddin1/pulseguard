package com.pulseguard.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Configures CORS on {@code /api/**} exclusively when {@code pulseguard.security.cors.allowed-origins}
 * is non-empty. Never combines wildcard origins with credentials.
 */
@Configuration
@EnableConfigurationProperties(SecurityProperties.class)
public class CorsConfig implements WebMvcConfigurer {

    private static final Logger log = LoggerFactory.getLogger(CorsConfig.class);

    private final SecurityProperties securityProperties;

    public CorsConfig(SecurityProperties securityProperties) {
        this.securityProperties = securityProperties;
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        List<String> allowedOrigins = securityProperties.getCors().getNormalizedAllowedOrigins();
        if (allowedOrigins.isEmpty()) {
            return;
        }

        if (allowedOrigins.contains("*")) {
            log.warn("CORS is configured with wildcard origin '*' on /api/**; credentials remain disabled.");
        }

        registry.addMapping("/api/**")
                .allowedOrigins(allowedOrigins.toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders(
                        "Authorization",
                        "Content-Type",
                        ApiKeyAuthFilter.API_KEY_HEADER,
                        "Accept",
                        "Origin",
                        "X-Requested-With",
                        "Cache-Control",
                        "Last-Event-ID"
                )
                .exposedHeaders("Location", "WWW-Authenticate")
                .allowCredentials(false)
                .maxAge(3600);
    }
}

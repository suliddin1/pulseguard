package com.pulseguard.security;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration properties for PulseGuard production API security, HTTP security headers, and CORS
 * ({@code pulseguard.security.*}).
 *
 * <p>Sensitive fields such as {@code apiKey.value} are never included in {@code toString()} output
 * or validation exception messages.
 */
@ConfigurationProperties(prefix = "pulseguard.security")
public class SecurityProperties implements InitializingBean {

    public static final int MIN_API_KEY_LENGTH = 16;

    private ApiKey apiKey = new ApiKey();
    private Headers headers = new Headers();
    private Cors cors = new Cors();

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    /**
     * Fails fast on startup if API key authentication is enabled without a valid key.
     */
    public void validate() {
        if (apiKey.isEnabled()) {
            String configuredKey = apiKey.getValue();
            if (configuredKey == null || configuredKey.isBlank() || configuredKey.trim().length() < MIN_API_KEY_LENGTH) {
                throw new IllegalStateException(
                        "API key authentication is enabled (pulseguard.security.api-key.enabled=true), "
                                + "but pulseguard.security.api-key.value must be non-blank and at least "
                                + MIN_API_KEY_LENGTH + " characters long."
                );
            }
        }
    }

    public ApiKey getApiKey() {
        return apiKey;
    }

    public void setApiKey(ApiKey apiKey) {
        this.apiKey = apiKey == null ? new ApiKey() : apiKey;
    }

    public Headers getHeaders() {
        return headers;
    }

    public void setHeaders(Headers headers) {
        this.headers = headers == null ? new Headers() : headers;
    }

    public Cors getCors() {
        return cors;
    }

    public void setCors(Cors cors) {
        this.cors = cors == null ? new Cors() : cors;
    }

    @Override
    public String toString() {
        return "SecurityProperties{apiKey=" + apiKey + ", headers=" + headers + ", cors=" + cors + '}';
    }

    public static class ApiKey {

        private boolean enabled = false;
        private String value = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getValue() {
            return value;
        }

        public void setValue(String value) {
            this.value = value == null ? "" : value;
        }

        @Override
        public String toString() {
            return "ApiKey{enabled=" + enabled + ", configured=" + (value != null && !value.isBlank()) + '}';
        }
    }

    public static class Headers {

        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        @Override
        public String toString() {
            return "Headers{enabled=" + enabled + '}';
        }
    }

    public static class Cors {

        private List<String> allowedOrigins = new ArrayList<>();

        public List<String> getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(List<String> allowedOrigins) {
            this.allowedOrigins = allowedOrigins == null ? new ArrayList<>() : new ArrayList<>(allowedOrigins);
        }

        /**
         * Returns trimmed, non-blank allowed origins.
         */
        public List<String> getNormalizedAllowedOrigins() {
            if (allowedOrigins == null || allowedOrigins.isEmpty()) {
                return List.of();
            }
            return allowedOrigins.stream()
                    .filter(origin -> origin != null && !origin.isBlank())
                    .map(String::trim)
                    .distinct()
                    .toList();
        }

        @Override
        public String toString() {
            return "Cors{allowedOriginsCount=" + getNormalizedAllowedOrigins().size() + '}';
        }
    }
}

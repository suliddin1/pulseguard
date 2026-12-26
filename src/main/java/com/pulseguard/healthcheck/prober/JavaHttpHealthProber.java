package com.pulseguard.healthcheck.prober;

import com.pulseguard.notification.security.DestinationNotAllowedException;
import com.pulseguard.notification.security.DestinationPolicy;
import com.pulseguard.notification.security.HostResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Component
public class JavaHttpHealthProber implements HttpHealthProber {

    private static final Logger log = LoggerFactory.getLogger(JavaHttpHealthProber.class);
    private static final String USER_AGENT = "PulseGuard-HealthProber/1.0";
    private static final com.pulseguard.notification.security.Redactor REDACTOR =
            new com.pulseguard.notification.security.Redactor(java.util.List.of());

    private final HttpClient httpClient;
    private final boolean blockPrivateNetworks;
    private final DestinationPolicy destinationPolicy;

    @Autowired
    public JavaHttpHealthProber(
            @Value("${pulseguard.healthcheck.block-private-networks:false}") boolean blockPrivateNetworks,
            @Autowired(required = false) HostResolver hostResolver
    ) {
        this(defaultHttpClient(), blockPrivateNetworks, hostResolver);
    }

    public JavaHttpHealthProber() {
        this(defaultHttpClient(), false, HostResolver.SYSTEM);
    }

    public JavaHttpHealthProber(HttpClient httpClient) {
        this(httpClient, false, HostResolver.SYSTEM);
    }

    public JavaHttpHealthProber(HttpClient httpClient, boolean blockPrivateNetworks, HostResolver hostResolver) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient must not be null");
        this.blockPrivateNetworks = blockPrivateNetworks;
        this.destinationPolicy = new DestinationPolicy(
                hostResolver != null ? hostResolver : HostResolver.SYSTEM,
                false,
                Set.of()
        );
    }

    private static HttpClient defaultHttpClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(60))
                .build();
    }

    public boolean isBlockPrivateNetworks() {
        return blockPrivateNetworks;
    }

    @Override
    public ProbeResult probe(String targetUrl, int timeoutMs) {
        int effectiveTimeout = Math.max(500, timeoutMs);
        long startTime = System.nanoTime();

        try {
            URI uri = URI.create(targetUrl);
            if (uri.getScheme() == null || (!uri.getScheme().equalsIgnoreCase("http") && !uri.getScheme().equalsIgnoreCase("https"))) {
                long elapsedMs = calculateElapsedMs(startTime);
                return ProbeResult.failure(elapsedMs, null, "Invalid URL scheme: only HTTP and HTTPS are supported");
            }

            if (blockPrivateNetworks) {
                destinationPolicy.resolve(toPolicyCheckUri(uri));
            }

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(Duration.ofMillis(effectiveTimeout))
                    .header("User-Agent", USER_AGENT)
                    .GET()
                    .build();

            log.debug("Probing target URL '{}' with timeout {}ms", REDACTOR.redact(targetUrl), effectiveTimeout);
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            long elapsedMs = calculateElapsedMs(startTime);
            int statusCode = response.statusCode();

            if (statusCode >= 200 && statusCode < 300) {
                log.debug("Probe to '{}' SUCCEEDED with HTTP {} in {}ms", REDACTOR.redact(targetUrl), statusCode, elapsedMs);
                return ProbeResult.success(elapsedMs, statusCode);
            } else {
                log.warn("Probe to '{}' FAILED with HTTP {} in {}ms", REDACTOR.redact(targetUrl), statusCode, elapsedMs);
                return ProbeResult.failure(elapsedMs, statusCode, "HTTP check returned non-2xx status: " + statusCode);
            }

        } catch (DestinationNotAllowedException ex) {
            long elapsedMs = calculateElapsedMs(startTime);
            String safeReason = REDACTOR.redact(ex.getMessage());
            log.warn("Probe to '{}' BLOCKED by destination policy in {}ms: {}",
                    REDACTOR.redact(targetUrl), elapsedMs, safeReason);
            return ProbeResult.failure(elapsedMs, null, "Blocked by destination policy: " + safeReason);

        } catch (HttpTimeoutException ex) {
            long elapsedMs = calculateElapsedMs(startTime);
            log.warn("Probe to '{}' TIMED OUT after {}ms: {}", REDACTOR.redact(targetUrl), elapsedMs, REDACTOR.redact(ex.getMessage()));
            return ProbeResult.timeout(elapsedMs, "HTTP probe timed out after " + effectiveTimeout + "ms");

        } catch (ConnectException ex) {
            long elapsedMs = calculateElapsedMs(startTime);
            log.warn("Probe to '{}' FAILED with connection refusal in {}ms: {}", REDACTOR.redact(targetUrl), elapsedMs, REDACTOR.redact(ex.getMessage()));
            return ProbeResult.failure(elapsedMs, null, "Connection refused: " + REDACTOR.redact(ex.getMessage()));

        } catch (UnknownHostException ex) {
            long elapsedMs = calculateElapsedMs(startTime);
            log.warn("Probe to '{}' FAILED with unknown host in {}ms: {}", REDACTOR.redact(targetUrl), elapsedMs, REDACTOR.redact(ex.getMessage()));
            return ProbeResult.failure(elapsedMs, null, "Unknown host: " + REDACTOR.redact(ex.getMessage()));

        } catch (IOException ex) {
            long elapsedMs = calculateElapsedMs(startTime);
            log.warn("Probe to '{}' FAILED with I/O error in {}ms: {}", REDACTOR.redact(targetUrl), elapsedMs, REDACTOR.redact(ex.getMessage()));
            return ProbeResult.failure(elapsedMs, null, "Network I/O error: " + REDACTOR.redact(ex.getMessage()));

        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            long elapsedMs = calculateElapsedMs(startTime);
            log.warn("Probe to '{}' was interrupted in {}ms", REDACTOR.redact(targetUrl), elapsedMs);
            return ProbeResult.failure(elapsedMs, null, "Health check probe was interrupted");

        } catch (IllegalArgumentException ex) {
            long elapsedMs = calculateElapsedMs(startTime);
            log.warn("Probe to '{}' failed with invalid URL: {}", REDACTOR.redact(targetUrl), REDACTOR.redact(ex.getMessage()));
            return ProbeResult.failure(elapsedMs, null, "Malformed URL: " + REDACTOR.redact(ex.getMessage()));

        } catch (Exception ex) {
            long elapsedMs = calculateElapsedMs(startTime);
            log.error("Unexpected error probing '{}' in {}ms: {}", REDACTOR.redact(targetUrl), elapsedMs, REDACTOR.redact(ex.getMessage()), ex);
            return ProbeResult.failure(elapsedMs, null, "Unexpected probe error: " + REDACTOR.redact(ex.getMessage()));
        }
    }

    /**
     * Normalizes plain {@code http} URIs to {@code https} strictly for {@link DestinationPolicy} evaluation
     * so all static SSRF checks (userinfo, missing host, non-canonical IPv4, IP literals) and DNS
     * private-network checks apply uniformly to both HTTP and HTTPS health check targets.
     */
    private URI toPolicyCheckUri(URI uri) {
        if ("http".equalsIgnoreCase(uri.getScheme())) {
            return URI.create("https" + uri.toString().substring(4));
        }
        return uri;
    }

    private long calculateElapsedMs(long startNanoTime) {
        return Math.max(0, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanoTime));
    }
}

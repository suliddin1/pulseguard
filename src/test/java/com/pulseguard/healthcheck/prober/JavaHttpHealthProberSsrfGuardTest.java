package com.pulseguard.healthcheck.prober;

import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.notification.security.HostResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JavaHttpHealthProberSsrfGuardTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "http://127.0.0.1:8080/health",
            "https://127.0.0.1/health",
            "http://[::1]:8080/health",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.0.0.1/admin",
            "http://172.16.5.10/health",
            "http://192.168.1.1/status",
            "http://100.64.0.1/internal",
            "http://0x7f000001/health",
            "http://2130706433/health",
            "http://0177.0.0.1/health",
            "http://[::ffff:127.0.0.1]/health",
            "https://user:supersecret@public.example.com/health"
    })
    @DisplayName("SSRF guard enabled blocks private, loopback, link-local, non-canonical IPv4, and credentialed URLs without sending HTTP traffic")
    void blocksPrivateAndUnsafeUrlsWhenEnabled(String blockedUrl) throws Exception {
        HttpClient mockClient = mock(HttpClient.class);
        HostResolver failIfCalled = host -> {
            throw new AssertionError("DNS should not be queried for statically blocked host: " + host);
        };
        JavaHttpHealthProber prober = new JavaHttpHealthProber(mockClient, true, failIfCalled);

        ProbeResult result = prober.probe(blockedUrl, 2000);

        assertThat(result.result()).isEqualTo(HealthCheckResult.FAILURE);
        assertThat(result.httpStatusCode()).isNull();
        assertThat(result.errorMessage()).startsWith("Blocked by destination policy:");
        assertThat(result.errorMessage()).doesNotContain("supersecret");
        assertThat(result.errorMessage()).doesNotContain("169.254.169.254");
        assertThat(result.errorMessage()).doesNotContain("127.0.0.1");
        verify(mockClient, never()).send(any(HttpRequest.class), any());
    }

    @Test
    @DisplayName("SSRF guard enabled blocks hostname resolving to private IP or mixed public+private DNS answer")
    void blocksHostnameResolvingToPrivateOrMixedIps() throws Exception {
        HttpClient mockClient = mock(HttpClient.class);
        HostResolver mixedResolver = host -> new InetAddress[]{
                InetAddress.getByAddress(new byte[]{93, (byte) 184, (byte) 216, 34}),
                InetAddress.getByAddress(new byte[]{10, 0, 0, 42})
        };
        JavaHttpHealthProber prober = new JavaHttpHealthProber(mockClient, true, mixedResolver);

        ProbeResult result = prober.probe("https://rebind.example.com/health", 2000);

        assertThat(result.result()).isEqualTo(HealthCheckResult.FAILURE);
        assertThat(result.httpStatusCode()).isNull();
        assertThat(result.errorMessage()).contains("Blocked by destination policy");
        assertThat(result.errorMessage()).doesNotContain("10.0.0.42");
        verify(mockClient, never()).send(any(HttpRequest.class), any());
    }

    @Test
    @DisplayName("SSRF guard enabled allows public HTTP and HTTPS endpoints whose DNS resolves solely to public IPs")
    @SuppressWarnings("unchecked")
    void allowsPublicEndpointsWhenGuardEnabled() throws Exception {
        HttpClient mockClient = mock(HttpClient.class);
        HttpResponse<Object> okResponse = mock(HttpResponse.class);
        when(okResponse.statusCode()).thenReturn(200);
        when(mockClient.send(any(HttpRequest.class), any())).thenReturn(okResponse);

        HostResolver publicResolver = host -> new InetAddress[]{
                InetAddress.getByAddress(new byte[]{93, (byte) 184, (byte) 216, 34})
        };
        JavaHttpHealthProber prober = new JavaHttpHealthProber(mockClient, true, publicResolver);

        ProbeResult httpsResult = prober.probe("https://api.example.com/health", 2000);
        ProbeResult httpResult = prober.probe("http://api.example.com/health", 2000);

        assertThat(httpsResult.result()).isEqualTo(HealthCheckResult.SUCCESS);
        assertThat(httpsResult.httpStatusCode()).isEqualTo(200);
        assertThat(httpResult.result()).isEqualTo(HealthCheckResult.SUCCESS);
        assertThat(httpResult.httpStatusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("SSRF guard disabled (default) allows private/loopback targets so intranet services work")
    @SuppressWarnings("unchecked")
    void allowsPrivateTargetsWhenGuardDisabled() throws Exception {
        HttpClient mockClient = mock(HttpClient.class);
        HttpResponse<Object> okResponse = mock(HttpResponse.class);
        when(okResponse.statusCode()).thenReturn(200);
        when(mockClient.send(any(HttpRequest.class), any())).thenReturn(okResponse);

        JavaHttpHealthProber prober = new JavaHttpHealthProber(mockClient);
        assertThat(prober.isBlockPrivateNetworks()).isFalse();

        ProbeResult result = prober.probe("http://127.0.0.1:8080/health", 2000);

        assertThat(result.result()).isEqualTo(HealthCheckResult.SUCCESS);
        assertThat(result.httpStatusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("SSRF guard enabled returns FAILURE cleanly when DNS resolution fails with UnknownHostException")
    void handlesUnknownHostCleanlyWhenGuardEnabled() throws Exception {
        HttpClient mockClient = mock(HttpClient.class);
        HostResolver failingResolver = host -> {
            throw new UnknownHostException("nxdomain.example.invalid");
        };
        JavaHttpHealthProber prober = new JavaHttpHealthProber(mockClient, true, failingResolver);

        ProbeResult result = prober.probe("https://nxdomain.example.invalid/health", 2000);

        assertThat(result.result()).isEqualTo(HealthCheckResult.FAILURE);
        assertThat(result.errorMessage()).startsWith("Unknown host:");
        verify(mockClient, never()).send(any(HttpRequest.class), any());
    }

    @Test
    @DisplayName("Spring property pulseguard.healthcheck.block-private-networks defaults to false and binds true when configured")
    void springPropertyBinding() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(JavaHttpHealthProber.class);

        runner.run(context -> {
            JavaHttpHealthProber prober = context.getBean(JavaHttpHealthProber.class);
            assertThat(prober.isBlockPrivateNetworks()).isFalse();
        });

        runner.withPropertyValues("pulseguard.healthcheck.block-private-networks=true")
                .run(context -> {
                    JavaHttpHealthProber prober = context.getBean(JavaHttpHealthProber.class);
                    assertThat(prober.isBlockPrivateNetworks()).isTrue();
                });
    }
}

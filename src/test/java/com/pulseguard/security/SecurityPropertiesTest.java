package com.pulseguard.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityPropertiesTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestSecurityPropertiesConfig.class);

    @Configuration
    @EnableConfigurationProperties(SecurityProperties.class)
    static class TestSecurityPropertiesConfig {
    }

    @Test
    @DisplayName("Default security properties disable API key auth, enable headers, and leave CORS empty")
    void defaultsAreSafe() {
        SecurityProperties props = new SecurityProperties();

        assertThat(props.getApiKey().isEnabled()).isFalse();
        assertThat(props.getApiKey().getValue()).isEmpty();
        assertThat(props.getHeaders().isEnabled()).isTrue();
        assertThat(props.getCors().getAllowedOrigins()).isEmpty();
        assertThat(props.getCors().getNormalizedAllowedOrigins()).isEmpty();
        assertThatCode(props::validate).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Validation fails fast with IllegalStateException when API key is enabled and blank")
    void validate_BlankKey_ThrowsIllegalStateException() {
        SecurityProperties props = new SecurityProperties();
        props.getApiKey().setEnabled(true);
        props.getApiKey().setValue("                    ");

        assertThatThrownBy(props::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("16");
    }

    @Test
    @DisplayName("Validation fails fast with IllegalStateException when API key is shorter than 16 chars and never leaks value")
    void validate_ShortKey_ThrowsWithoutLeakingKey() {
        String shortSecret = "too-short-12345"; // 15 chars
        SecurityProperties props = new SecurityProperties();
        props.getApiKey().setEnabled(true);
        props.getApiKey().setValue(shortSecret);

        assertThatThrownBy(props::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining(shortSecret);
    }

    @Test
    @DisplayName("Validation rejects whitespace-padded short keys")
    void validate_WhitespacePaddedShortKey_Throws() {
        String paddedShort = "   short-key   ";
        SecurityProperties props = new SecurityProperties();
        props.getApiKey().setEnabled(true);
        props.getApiKey().setValue(paddedShort);

        assertThatThrownBy(props::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("short-key");
    }

    @Test
    @DisplayName("Validation succeeds when API key is enabled with at least 16 characters")
    void validate_Valid16CharKey_Succeeds() {
        SecurityProperties props = new SecurityProperties();
        props.getApiKey().setEnabled(true);
        props.getApiKey().setValue("0123456789abcdef");

        assertThatCode(props::validate).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("toString() never exposes configured API key secret")
    void toString_NeverLeaksApiKey() {
        String secret = "super-secret-production-key-987654321";
        SecurityProperties props = new SecurityProperties();
        props.getApiKey().setEnabled(true);
        props.getApiKey().setValue(secret);

        assertThat(props.toString()).doesNotContain(secret);
        assertThat(props.getApiKey().toString()).doesNotContain(secret);
    }

    @Test
    @DisplayName("Normalized CORS allowed origins trims whitespace, drops blanks, and deduplicates")
    void normalizedAllowedOrigins_CleansInput() {
        SecurityProperties props = new SecurityProperties();
        props.getCors().setAllowedOrigins(List.of(
                " https://ops.example.com ",
                "",
                "   ",
                "https://ops.example.com",
                "https://admin.example.com"
        ));

        assertThat(props.getCors().getNormalizedAllowedOrigins())
                .containsExactly("https://ops.example.com", "https://admin.example.com");
    }

    @Test
    @DisplayName("Spring startup fails fast when pulseguard.security.api-key.enabled=true and key is missing")
    void springStartup_MissingKeyWhenEnabled_FailsFast() {
        contextRunner
                .withPropertyValues("pulseguard.security.api-key.enabled=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class);
                });
    }

    @Test
    @DisplayName("Spring startup fails fast when pulseguard.security.api-key.enabled=true and key is too short")
    void springStartup_ShortKeyWhenEnabled_FailsFastWithoutLeakingKey() {
        String shortSecret = "short-key-999";
        contextRunner
                .withPropertyValues(
                        "pulseguard.security.api-key.enabled=true",
                        "pulseguard.security.api-key.value=" + shortSecret
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class);
                    assertThat(context.getStartupFailure().getCause().getMessage())
                            .doesNotContain(shortSecret);
                });
    }

    @Test
    @DisplayName("Spring startup binds valid security properties and comma-separated CORS origins")
    void springStartup_ValidProperties_BindsCleanly() {
        contextRunner
                .withPropertyValues(
                        "pulseguard.security.api-key.enabled=true",
                        "pulseguard.security.api-key.value=valid-api-key-with-sufficient-entropy",
                        "pulseguard.security.headers.enabled=false",
                        "pulseguard.security.cors.allowed-origins=https://a.example.com, https://b.example.com"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    SecurityProperties props = context.getBean(SecurityProperties.class);
                    assertThat(props.getApiKey().isEnabled()).isTrue();
                    assertThat(props.getHeaders().isEnabled()).isFalse();
                    assertThat(props.getCors().getNormalizedAllowedOrigins())
                            .containsExactly("https://a.example.com", "https://b.example.com");
                });
    }
}

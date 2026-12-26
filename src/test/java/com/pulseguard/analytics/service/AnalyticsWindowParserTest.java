package com.pulseguard.analytics.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnalyticsWindowParserTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-06-15T12:00:00Z");

    @Test
    @DisplayName("Null window defaults to 24 hours")
    void parseWindowDuration_Null_ReturnsDefault24h() {
        assertThat(AnalyticsWindowParser.parseWindowDuration(null)).isEqualTo(Duration.ofHours(24));
    }

    @Test
    @DisplayName("Parses supported shorthand windows and case-insensitive units")
    void parseWindowDuration_Shorthands_ReturnsExpectedDurations() {
        assertThat(AnalyticsWindowParser.parseWindowDuration("1h")).isEqualTo(Duration.ofHours(1));
        assertThat(AnalyticsWindowParser.parseWindowDuration("6h")).isEqualTo(Duration.ofHours(6));
        assertThat(AnalyticsWindowParser.parseWindowDuration("24h")).isEqualTo(Duration.ofHours(24));
        assertThat(AnalyticsWindowParser.parseWindowDuration("7d")).isEqualTo(Duration.ofDays(7));
        assertThat(AnalyticsWindowParser.parseWindowDuration("30d")).isEqualTo(Duration.ofDays(30));
        assertThat(AnalyticsWindowParser.parseWindowDuration("90d")).isEqualTo(Duration.ofDays(90));
        assertThat(AnalyticsWindowParser.parseWindowDuration("30m")).isEqualTo(Duration.ofMinutes(30));
        assertThat(AnalyticsWindowParser.parseWindowDuration(" 6H ")).isEqualTo(Duration.ofHours(6));
    }

    @Test
    @DisplayName("Parses valid ISO-8601 durations up to 90 days")
    void parseWindowDuration_Iso8601_ReturnsExpectedDurations() {
        assertThat(AnalyticsWindowParser.parseWindowDuration("PT6H")).isEqualTo(Duration.ofHours(6));
        assertThat(AnalyticsWindowParser.parseWindowDuration("PT45M")).isEqualTo(Duration.ofMinutes(45));
        assertThat(AnalyticsWindowParser.parseWindowDuration("P7D")).isEqualTo(Duration.ofDays(7));
        assertThat(AnalyticsWindowParser.parseWindowDuration("P90D")).isEqualTo(Duration.ofDays(90));
        assertThat(AnalyticsWindowParser.parseWindowDuration("P1DT12H")).isEqualTo(Duration.ofHours(36));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "0h",
            "0d",
            "-1h",
            "-7d",
            "91d",
            "2161h",
            "PT0S",
            "-PT1H",
            "P91D",
            "PT2161H",
            "invalid",
            "5w",
            "P1M",
            "99999999999999999999999d"
    })
    @DisplayName("Rejects invalid, non-positive, or >90d window values")
    void parseWindowDuration_Invalid_ThrowsIllegalArgument(String invalidWindow) {
        assertThatThrownBy(() -> AnalyticsWindowParser.parseWindowDuration(invalidWindow))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("from and to override window when both are provided")
    void resolveRange_FromAndTo_OverrideWindow() {
        Instant from = FIXED_NOW.minus(Duration.ofDays(10));
        Instant to = FIXED_NOW.minus(Duration.ofDays(2));

        AnalyticsWindowParser.TimeRange range = AnalyticsWindowParser.resolveRange("invalid-ignored", from, to, FIXED_NOW);

        assertThat(range.start()).isEqualTo(from);
        assertThat(range.end()).isEqualTo(to);
    }

    @Test
    @DisplayName("Allows exact 90-day custom from/to span")
    void resolveRange_Exact90Days_Allowed() {
        Instant from = FIXED_NOW.minus(Duration.ofDays(90));

        AnalyticsWindowParser.TimeRange range = AnalyticsWindowParser.resolveRange(null, from, FIXED_NOW, FIXED_NOW);

        assertThat(range.start()).isEqualTo(from);
        assertThat(range.end()).isEqualTo(FIXED_NOW);
    }

    @Test
    @DisplayName("Rejects from equal to to, from after to, and span exceeding 90 days")
    void resolveRange_InvalidFromTo_ThrowsIllegalArgument() {
        assertThatThrownBy(() -> AnalyticsWindowParser.resolveRange(null, FIXED_NOW, FIXED_NOW, FIXED_NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("strictly before");

        assertThatThrownBy(() -> AnalyticsWindowParser.resolveRange(null, FIXED_NOW.plusSeconds(1), FIXED_NOW, FIXED_NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("strictly before");

        Instant tooOld = FIXED_NOW.minus(Duration.ofDays(90)).minusSeconds(1);
        assertThatThrownBy(() -> AnalyticsWindowParser.resolveRange(null, tooOld, FIXED_NOW, FIXED_NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("90 days");
    }

    @Test
    @DisplayName("Handles one-sided from or to gracefully")
    void resolveRange_OneSidedFromOrTo() {
        Instant from = FIXED_NOW.minus(Duration.ofHours(3));
        AnalyticsWindowParser.TimeRange fromOnly = AnalyticsWindowParser.resolveRange(null, from, null, FIXED_NOW);
        assertThat(fromOnly.start()).isEqualTo(from);
        assertThat(fromOnly.end()).isEqualTo(FIXED_NOW);

        Instant to = FIXED_NOW.minus(Duration.ofHours(2));
        AnalyticsWindowParser.TimeRange toOnly = AnalyticsWindowParser.resolveRange("6h", null, to, FIXED_NOW);
        assertThat(toOnly.start()).isEqualTo(to.minus(Duration.ofHours(6)));
        assertThat(toOnly.end()).isEqualTo(to);
    }

    @Test
    @DisplayName("Validates buckets within 1..96 with default 24")
    void resolveBuckets_ValidAndInvalid() {
        assertThat(AnalyticsWindowParser.resolveBuckets(null)).isEqualTo(24);
        assertThat(AnalyticsWindowParser.resolveBuckets(1)).isEqualTo(1);
        assertThat(AnalyticsWindowParser.resolveBuckets(24)).isEqualTo(24);
        assertThat(AnalyticsWindowParser.resolveBuckets(96)).isEqualTo(96);

        assertThatThrownBy(() -> AnalyticsWindowParser.resolveBuckets(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AnalyticsWindowParser.resolveBuckets(-3))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AnalyticsWindowParser.resolveBuckets(97))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

package com.pulseguard.analytics.service;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AnalyticsWindowParser {

    public static final Duration DEFAULT_WINDOW = Duration.ofHours(24);
    public static final Duration MAX_WINDOW = Duration.ofDays(90);
    public static final int DEFAULT_BUCKETS = 24;
    public static final int MIN_BUCKETS = 1;
    public static final int MAX_BUCKETS = 96;

    private static final Pattern SHORTHAND_PATTERN = Pattern.compile("^([+-]?\\d+)([mhdMHD])$");

    private AnalyticsWindowParser() {
    }

    public record TimeRange(Instant start, Instant end) {
    }

    public static Duration parseWindowDuration(String window) {
        if (window == null) {
            return DEFAULT_WINDOW;
        }
        String trimmed = window.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Parameter 'window' must not be blank");
        }

        Duration parsed;
        Matcher matcher = SHORTHAND_PATTERN.matcher(trimmed);
        if (matcher.matches()) {
            parsed = parseShorthand(trimmed, matcher.group(1), matcher.group(2));
        } else {
            try {
                parsed = Duration.parse(trimmed);
            } catch (DateTimeParseException ex) {
                throw new IllegalArgumentException(
                        "Invalid window format: '" + window + "'. Expected shorthand (e.g. 1h, 6h, 24h, 7d, 30d) or ISO-8601 duration (e.g. PT6H)"
                );
            }
        }

        if (parsed.isZero() || parsed.isNegative()) {
            throw new IllegalArgumentException("Window duration must be positive: '" + window + "'");
        }
        if (parsed.compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("Window duration must not exceed 90 days: '" + window + "'");
        }
        return parsed;
    }

    public static TimeRange resolveRange(String window, Instant from, Instant to, Instant now) {
        Objects.requireNonNull(now, "now must not be null");

        if (from != null && to != null) {
            validateRange(from, to);
            return new TimeRange(from, to);
        }
        if (from != null) {
            validateRange(from, now);
            return new TimeRange(from, now);
        }

        Duration duration = parseWindowDuration(window);
        Instant effectiveEnd = to != null ? to : now;
        Instant effectiveStart = effectiveEnd.minus(duration);
        return new TimeRange(effectiveStart, effectiveEnd);
    }

    public static int resolveBuckets(Integer buckets) {
        if (buckets == null) {
            return DEFAULT_BUCKETS;
        }
        if (buckets < MIN_BUCKETS || buckets > MAX_BUCKETS) {
            throw new IllegalArgumentException(
                    "Parameter 'buckets' must be between " + MIN_BUCKETS + " and " + MAX_BUCKETS + ", got: " + buckets
            );
        }
        return buckets;
    }

    private static void validateRange(Instant from, Instant to) {
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("'from' timestamp must be strictly before 'to' timestamp");
        }
        if (Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("Requested time range must not exceed 90 days");
        }
    }

    private static Duration parseShorthand(String original, String amountText, String unitText) {
        long amount;
        try {
            amount = Long.parseLong(amountText);
        } catch (NumberFormatException ex) {
            if (amountText.startsWith("-")) {
                throw new IllegalArgumentException("Window duration must be positive: '" + original + "'");
            }
            throw new IllegalArgumentException("Window duration must not exceed 90 days: '" + original + "'");
        }

        if (amount <= 0) {
            throw new IllegalArgumentException("Window duration must be positive: '" + original + "'");
        }

        try {
            return switch (unitText.toLowerCase(Locale.ROOT)) {
                case "m" -> Duration.ofMinutes(amount);
                case "h" -> Duration.ofHours(amount);
                case "d" -> Duration.ofDays(amount);
                default -> throw new IllegalArgumentException("Invalid window unit: '" + unitText + "'");
            };
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("Window duration must not exceed 90 days: '" + original + "'");
        }
    }
}

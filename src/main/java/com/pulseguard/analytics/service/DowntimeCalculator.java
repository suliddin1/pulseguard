package com.pulseguard.analytics.service;

import com.pulseguard.analytics.repository.IncidentInterval;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Computes total incident downtime within a window by clamping each incident interval
 * {@code [startedAt, resolvedAt ?? windowEnd]} to {@code [windowStart, windowEnd]}
 * and merging overlapping or adjacent intervals so concurrent incidents are never double-counted.
 */
public final class DowntimeCalculator {

    private DowntimeCalculator() {
    }

    private record ClampedInterval(Instant start, Instant end) {
    }

    public static long calculateDowntimeSeconds(
            List<IncidentInterval> incidents,
            Instant windowStart,
            Instant windowEnd
    ) {
        Objects.requireNonNull(windowStart, "windowStart must not be null");
        Objects.requireNonNull(windowEnd, "windowEnd must not be null");

        if (incidents == null || incidents.isEmpty() || !windowStart.isBefore(windowEnd)) {
            return 0L;
        }

        List<ClampedInterval> clamped = new ArrayList<>(incidents.size());
        for (IncidentInterval incident : incidents) {
            if (incident == null || incident.startedAt() == null) {
                continue;
            }
            Instant rawStart = incident.startedAt();
            Instant rawEnd = incident.resolvedAt() != null ? incident.resolvedAt() : windowEnd;

            Instant effectiveStart = rawStart.isBefore(windowStart) ? windowStart : rawStart;
            Instant effectiveEnd = rawEnd.isAfter(windowEnd) ? windowEnd : rawEnd;

            if (effectiveStart.isBefore(effectiveEnd)) {
                clamped.add(new ClampedInterval(effectiveStart, effectiveEnd));
            }
        }

        if (clamped.isEmpty()) {
            return 0L;
        }

        clamped.sort(Comparator.comparing(ClampedInterval::start).thenComparing(ClampedInterval::end));

        Duration totalDowntime = Duration.ZERO;
        Instant mergedStart = clamped.get(0).start();
        Instant mergedEnd = clamped.get(0).end();

        for (int i = 1; i < clamped.size(); i++) {
            ClampedInterval next = clamped.get(i);
            if (!next.start().isAfter(mergedEnd)) {
                if (next.end().isAfter(mergedEnd)) {
                    mergedEnd = next.end();
                }
            } else {
                totalDowntime = totalDowntime.plus(Duration.between(mergedStart, mergedEnd));
                mergedStart = next.start();
                mergedEnd = next.end();
            }
        }
        totalDowntime = totalDowntime.plus(Duration.between(mergedStart, mergedEnd));

        return totalDowntime.toSeconds();
    }
}

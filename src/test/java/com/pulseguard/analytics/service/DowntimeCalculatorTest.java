package com.pulseguard.analytics.service;

import com.pulseguard.analytics.repository.IncidentInterval;
import com.pulseguard.incident.model.IncidentStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DowntimeCalculatorTest {

    private static final Instant WINDOW_START = Instant.parse("2026-06-15T10:00:00Z");
    private static final Instant WINDOW_END = Instant.parse("2026-06-15T11:00:00Z");

    @Test
    @DisplayName("Empty or null incidents produce 0 downtime")
    void calculateDowntime_Empty_ReturnsZero() {
        assertThat(DowntimeCalculator.calculateDowntimeSeconds(List.of(), WINDOW_START, WINDOW_END)).isZero();
        assertThat(DowntimeCalculator.calculateDowntimeSeconds(null, WINDOW_START, WINDOW_END)).isZero();
    }

    @Test
    @DisplayName("Clamps open incident and incidents extending outside the window")
    void calculateDowntime_ClampsToWindowBounds() {
        // Started 30m before window, resolved 10m into window -> 600s
        IncidentInterval preWindow = new IncidentInterval(
                IncidentStatus.RESOLVED,
                WINDOW_START.minusSeconds(1800),
                WINDOW_START.plusSeconds(600)
        );
        // Started 50m into window, still open -> clamped to windowEnd -> 600s
        IncidentInterval stillOpen = new IncidentInterval(
                IncidentStatus.OPEN,
                WINDOW_START.plusSeconds(3000),
                null
        );

        long downtime = DowntimeCalculator.calculateDowntimeSeconds(
                List.of(preWindow, stillOpen),
                WINDOW_START,
                WINDOW_END
        );

        assertThat(downtime).isEqualTo(1200L);
    }

    @Test
    @DisplayName("Merges overlapping, nested, and adjacent intervals without double-counting")
    void calculateDowntime_MergesOverlappingAndNestedIntervals() {
        // [10:05, 10:20] (900s)
        IncidentInterval a = new IncidentInterval(
                IncidentStatus.RESOLVED,
                WINDOW_START.plusSeconds(300),
                WINDOW_START.plusSeconds(1200)
        );
        // [10:10, 10:25] overlaps a -> combined [10:05, 10:25] (1200s)
        IncidentInterval b = new IncidentInterval(
                IncidentStatus.RESOLVED,
                WINDOW_START.plusSeconds(600),
                WINDOW_START.plusSeconds(1500)
        );
        // [10:12, 10:15] fully nested inside combined interval -> adds 0s
        IncidentInterval nested = new IncidentInterval(
                IncidentStatus.RESOLVED,
                WINDOW_START.plusSeconds(720),
                WINDOW_START.plusSeconds(900)
        );
        // [10:25, 10:30] adjacent to b -> combined [10:05, 10:30] (1500s)
        IncidentInterval adjacent = new IncidentInterval(
                IncidentStatus.RESOLVED,
                WINDOW_START.plusSeconds(1500),
                WINDOW_START.plusSeconds(1800)
        );
        // [10:45, 10:50] disjoint -> adds 300s (total 1800s)
        IncidentInterval disjoint = new IncidentInterval(
                IncidentStatus.RESOLVED,
                WINDOW_START.plusSeconds(2700),
                WINDOW_START.plusSeconds(3000)
        );

        // Intentionally supply unsorted list
        long downtime = DowntimeCalculator.calculateDowntimeSeconds(
                List.of(disjoint, adjacent, nested, b, a),
                WINDOW_START,
                WINDOW_END
        );

        assertThat(downtime).isEqualTo(1800L);
    }

    @Test
    @DisplayName("Open incident spanning before windowStart never exceeds full window duration")
    void calculateDowntime_FullWindowOpenIncident_CappedAtWindowDuration() {
        IncidentInterval longRunning = new IncidentInterval(
                IncidentStatus.OPEN,
                WINDOW_START.minusSeconds(86400),
                null
        );

        long downtime = DowntimeCalculator.calculateDowntimeSeconds(
                List.of(longRunning),
                WINDOW_START,
                WINDOW_END
        );

        assertThat(downtime).isEqualTo(3600L);
    }

    @Test
    @DisplayName("Historical incident resolved after windowEnd is clamped to windowEnd")
    void calculateDowntime_ResolvedAfterWindowEnd_Clamped() {
        IncidentInterval resolvedLater = new IncidentInterval(
                IncidentStatus.RESOLVED,
                WINDOW_START.plusSeconds(2400),
                WINDOW_END.plusSeconds(1800)
        );

        long downtime = DowntimeCalculator.calculateDowntimeSeconds(
                List.of(resolvedLater),
                WINDOW_START,
                WINDOW_END
        );

        assertThat(downtime).isEqualTo(1200L);
    }

    @Test
    @DisplayName("Incidents completely outside the window contribute 0 downtime")
    void calculateDowntime_OutsideWindow_ReturnsZero() {
        IncidentInterval before = new IncidentInterval(
                IncidentStatus.RESOLVED,
                WINDOW_START.minusSeconds(600),
                WINDOW_START.minusSeconds(60)
        );
        IncidentInterval after = new IncidentInterval(
                IncidentStatus.RESOLVED,
                WINDOW_END.plusSeconds(60),
                WINDOW_END.plusSeconds(600)
        );

        long downtime = DowntimeCalculator.calculateDowntimeSeconds(
                List.of(before, after),
                WINDOW_START,
                WINDOW_END
        );

        assertThat(downtime).isZero();
    }
}

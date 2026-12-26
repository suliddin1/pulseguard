package com.pulseguard.realtime.event;

import java.time.Instant;

public record HeartbeatEvent(
        Instant timestamp
) {
}

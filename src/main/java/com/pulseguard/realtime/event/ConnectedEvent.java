package com.pulseguard.realtime.event;

import java.time.Instant;

public record ConnectedEvent(
        Instant connectedAt,
        int activeSubscribers
) {
}

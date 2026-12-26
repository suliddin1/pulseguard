package com.pulseguard.realtime.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "pulseguard.realtime")
public class RealtimeProperties {

    private int maxSubscribers = 100;
    private long heartbeatIntervalMs = 25_000L;
    private long emitterTimeoutMs = 0L;
    private int eventQueueCapacity = 256;

    public int getMaxSubscribers() {
        return maxSubscribers;
    }

    public void setMaxSubscribers(int maxSubscribers) {
        this.maxSubscribers = Math.max(1, maxSubscribers);
    }

    public long getHeartbeatIntervalMs() {
        return heartbeatIntervalMs;
    }

    public void setHeartbeatIntervalMs(long heartbeatIntervalMs) {
        this.heartbeatIntervalMs = Math.max(1_000L, heartbeatIntervalMs);
    }

    public long getEmitterTimeoutMs() {
        return emitterTimeoutMs;
    }

    public void setEmitterTimeoutMs(long emitterTimeoutMs) {
        this.emitterTimeoutMs = Math.max(0L, emitterTimeoutMs);
    }

    public int getEventQueueCapacity() {
        return eventQueueCapacity;
    }

    public void setEventQueueCapacity(int eventQueueCapacity) {
        this.eventQueueCapacity = Math.max(16, eventQueueCapacity);
    }
}

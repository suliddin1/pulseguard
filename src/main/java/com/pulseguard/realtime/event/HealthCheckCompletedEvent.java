package com.pulseguard.realtime.event;

import com.pulseguard.healthcheck.model.HealthCheck;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.service.model.MonitoredService;
import com.pulseguard.service.model.ServiceStatus;

import java.time.Instant;
import java.util.UUID;

public record HealthCheckCompletedEvent(
        UUID serviceId,
        String serviceName,
        ServiceStatus serviceStatus,
        HealthCheckResult result,
        long responseTimeMs,
        Integer httpStatusCode,
        Instant checkedAt
) {

    public static HealthCheckCompletedEvent from(MonitoredService service, HealthCheck check) {
        return new HealthCheckCompletedEvent(
                service.getId(),
                service.getName(),
                service.getStatus(),
                check.getResult(),
                check.getResponseTimeMs(),
                check.getHttpStatusCode(),
                check.getCheckedAt()
        );
    }
}

package com.pulseguard.analytics.repository;

import com.pulseguard.service.model.ServiceStatus;

import java.util.UUID;

public record ServiceSnapshot(
        UUID id,
        String name,
        ServiceStatus status,
        boolean enabled
) {
}

package com.pulseguard.analytics.service;

import com.pulseguard.analytics.dto.FleetOverviewResponse;
import com.pulseguard.analytics.dto.ServiceAnalyticsResponse;

import java.time.Instant;
import java.util.UUID;

public interface AnalyticsService {

    FleetOverviewResponse getFleetOverview();

    ServiceAnalyticsResponse getServiceAnalytics(
            UUID serviceId,
            String window,
            Instant from,
            Instant to,
            Integer buckets
    );
}

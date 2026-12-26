package com.pulseguard.analytics.controller;

import com.pulseguard.analytics.dto.FleetOverviewResponse;
import com.pulseguard.analytics.dto.ServiceAnalyticsResponse;
import com.pulseguard.analytics.service.AnalyticsService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class AnalyticsController {

    private final AnalyticsService analyticsService;

    public AnalyticsController(AnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @GetMapping("/analytics/overview")
    public ResponseEntity<FleetOverviewResponse> getFleetOverview() {
        return ResponseEntity.ok(analyticsService.getFleetOverview());
    }

    @GetMapping("/services/{serviceId}/analytics")
    public ResponseEntity<ServiceAnalyticsResponse> getServiceAnalytics(
            @PathVariable UUID serviceId,
            @RequestParam(required = false) String window,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) Integer buckets
    ) {
        ServiceAnalyticsResponse response = analyticsService.getServiceAnalytics(serviceId, window, from, to, buckets);
        return ResponseEntity.ok(response);
    }
}

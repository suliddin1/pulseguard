package com.pulseguard.analytics.service;

import com.pulseguard.analytics.dto.FleetOverviewResponse;
import com.pulseguard.analytics.dto.ServiceAnalyticsResponse;
import com.pulseguard.analytics.repository.AnalyticsQueryRepository;
import com.pulseguard.analytics.repository.FleetCheckCounts;
import com.pulseguard.analytics.repository.FleetIncidentCounts;
import com.pulseguard.analytics.repository.FleetNotificationCounts;
import com.pulseguard.analytics.repository.FleetServiceCounts;
import com.pulseguard.analytics.repository.HealthCheckSample;
import com.pulseguard.analytics.repository.IncidentInterval;
import com.pulseguard.analytics.repository.ServiceSnapshot;
import com.pulseguard.common.exception.ResourceNotFoundException;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.incident.model.IncidentStatus;
import com.pulseguard.incident.stats.PercentileCalculator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class AnalyticsServiceImpl implements AnalyticsService {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsServiceImpl.class);
    private static final Duration OVERVIEW_LOOKBACK = Duration.ofHours(24);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1000);
    private static final BigInteger NANOS_PER_SECOND = BigInteger.valueOf(1_000_000_000L);

    private final AnalyticsQueryRepository analyticsQueryRepository;
    private final Clock clock;

    @Autowired
    public AnalyticsServiceImpl(
            AnalyticsQueryRepository analyticsQueryRepository,
            ObjectProvider<Clock> clockProvider
    ) {
        this(analyticsQueryRepository, clockProvider != null ? clockProvider.getIfAvailable(Clock::systemUTC) : Clock.systemUTC());
    }

    public AnalyticsServiceImpl(AnalyticsQueryRepository analyticsQueryRepository, Clock clock) {
        this.analyticsQueryRepository = Objects.requireNonNull(analyticsQueryRepository, "analyticsQueryRepository must not be null");
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    public FleetOverviewResponse getFleetOverview() {
        Instant now = clock.instant();
        Instant since24h = now.minus(OVERVIEW_LOOKBACK);

        FleetServiceCounts serviceCounts = analyticsQueryRepository.fetchFleetServiceCounts();
        FleetIncidentCounts incidentCounts = analyticsQueryRepository.fetchFleetIncidentCounts(since24h, now);
        FleetNotificationCounts notificationCounts = analyticsQueryRepository.fetchFleetNotificationCounts(since24h, now);
        FleetCheckCounts checkCounts = analyticsQueryRepository.fetchFleetCheckCounts(since24h, now);

        Double globalUptimePercent = checkCounts.total() == 0L
                ? null
                : calculatePercentage(checkCounts.success(), checkCounts.total());

        return new FleetOverviewResponse(
                now,
                new FleetOverviewResponse.ServicesSummary(
                        serviceCounts.total(),
                        serviceCounts.enabled(),
                        serviceCounts.disabled(),
                        serviceCounts.healthy(),
                        serviceCounts.degraded(),
                        serviceCounts.unhealthy(),
                        serviceCounts.unknown()
                ),
                new FleetOverviewResponse.IncidentsSummary(
                        incidentCounts.openTotal(),
                        incidentCounts.openCritical(),
                        incidentCounts.openWarning(),
                        incidentCounts.resolvedLast24h()
                ),
                new FleetOverviewResponse.NotificationsSummary(
                        notificationCounts.pending(),
                        notificationCounts.processing(),
                        notificationCounts.deliveredLast24h(),
                        notificationCounts.dead()
                ),
                new FleetOverviewResponse.ChecksSummary(
                        checkCounts.total(),
                        checkCounts.success(),
                        checkCounts.failure(),
                        checkCounts.timeout(),
                        globalUptimePercent
                )
        );
    }

    @Override
    public ServiceAnalyticsResponse getServiceAnalytics(
            UUID serviceId,
            String window,
            Instant from,
            Instant to,
            Integer buckets
    ) {
        Objects.requireNonNull(serviceId, "serviceId must not be null");

        Instant now = clock.instant();
        int bucketCount = AnalyticsWindowParser.resolveBuckets(buckets);
        AnalyticsWindowParser.TimeRange range = AnalyticsWindowParser.resolveRange(window, from, to, now);

        ServiceSnapshot service = analyticsQueryRepository.findServiceSnapshot(serviceId)
                .orElseThrow(() -> new ResourceNotFoundException("Service", serviceId));

        List<HealthCheckSample> rawSamples = analyticsQueryRepository.findHealthCheckSamples(
                serviceId,
                range.start(),
                range.end()
        );
        if (rawSamples.size() >= AnalyticsQueryRepository.MAX_CHECK_SAMPLES) {
            log.warn("Analytics check query for service '{}' ({}) reached maximum sample bound of {} rows",
                    service.name(), serviceId, AnalyticsQueryRepository.MAX_CHECK_SAMPLES);
        }

        List<HealthCheckSample> samples = ensureChronologicalOrder(rawSamples);

        long successChecks = 0L;
        long failureChecks = 0L;
        long timeoutChecks = 0L;
        long latencySumMs = 0L;
        List<Long> successfulLatencies = new ArrayList<>();

        for (HealthCheckSample sample : samples) {
            if (sample.result() == HealthCheckResult.SUCCESS) {
                successChecks++;
                long latency = Math.max(0L, sample.responseTimeMs());
                latencySumMs += latency;
                successfulLatencies.add(latency);
            } else if (sample.result() == HealthCheckResult.FAILURE) {
                failureChecks++;
            } else if (sample.result() == HealthCheckResult.TIMEOUT) {
                timeoutChecks++;
            }
        }

        long totalChecks = successChecks + failureChecks + timeoutChecks;
        Double uptimePercent = totalChecks == 0L ? null : calculatePercentage(successChecks, totalChecks);
        double errorRate = totalChecks == 0L ? 0.0 : calculateErrorRate(failureChecks + timeoutChecks, totalChecks);
        ServiceAnalyticsResponse.LatencyStats latencyStats = buildLatencyStats(successfulLatencies, latencySumMs);

        List<IncidentInterval> incidents = analyticsQueryRepository.findIncidentIntervals(
                serviceId,
                range.start(),
                range.end()
        );
        if (incidents.size() >= AnalyticsQueryRepository.MAX_INCIDENT_SAMPLES) {
            log.warn("Analytics incident query for service '{}' ({}) reached maximum sample bound of {} rows",
                    service.name(), serviceId, AnalyticsQueryRepository.MAX_INCIDENT_SAMPLES);
        }

        ServiceAnalyticsResponse.IncidentStats incidentStats = buildIncidentStats(incidents, range.start(), range.end());
        List<ServiceAnalyticsResponse.TimeSeriesBucket> series = buildTimeSeries(
                samples,
                range.start(),
                range.end(),
                bucketCount
        );

        return new ServiceAnalyticsResponse(
                service.id(),
                service.name(),
                service.status(),
                service.enabled(),
                range.start(),
                range.end(),
                totalChecks,
                successChecks,
                failureChecks,
                timeoutChecks,
                uptimePercent,
                errorRate,
                latencyStats,
                incidentStats,
                series
        );
    }

    private ServiceAnalyticsResponse.LatencyStats buildLatencyStats(List<Long> latencies, long latencySumMs) {
        if (latencies.isEmpty()) {
            return ServiceAnalyticsResponse.LatencyStats.empty();
        }
        Collections.sort(latencies);
        Long minMs = latencies.get(0);
        Long maxMs = latencies.get(latencies.size() - 1);
        Double avgMs = divideAndRound(BigDecimal.valueOf(latencySumMs), BigDecimal.valueOf(latencies.size()), 2);
        Double p50Ms = roundDouble(PercentileCalculator.calculatePercentile(latencies, 50.0), 2);
        Double p95Ms = roundDouble(PercentileCalculator.calculatePercentile(latencies, 95.0), 2);
        Double p99Ms = roundDouble(PercentileCalculator.calculatePercentile(latencies, 99.0), 2);

        return new ServiceAnalyticsResponse.LatencyStats(minMs, avgMs, p50Ms, p95Ms, p99Ms, maxMs);
    }

    private ServiceAnalyticsResponse.IncidentStats buildIncidentStats(
            List<IncidentInterval> incidents,
            Instant windowStart,
            Instant windowEnd
    ) {
        long totalInWindow = incidents.size();
        long openCount = 0L;
        long resolvedInWindow = 0L;
        long totalRecoveryMillis = 0L;

        for (IncidentInterval incident : incidents) {
            if (incident.status() == IncidentStatus.OPEN) {
                openCount++;
            } else if (incident.status() == IncidentStatus.RESOLVED
                    && incident.startedAt() != null
                    && incident.resolvedAt() != null
                    && !incident.resolvedAt().isBefore(windowStart)
                    && !incident.resolvedAt().isAfter(windowEnd)) {
                resolvedInWindow++;
                long recoveryMillis = Math.max(0L, Duration.between(incident.startedAt(), incident.resolvedAt()).toMillis());
                totalRecoveryMillis += recoveryMillis;
            }
        }

        Double mttrSeconds = resolvedInWindow == 0L
                ? null
                : divideAndRound(
                        BigDecimal.valueOf(totalRecoveryMillis),
                        BigDecimal.valueOf(resolvedInWindow).multiply(THOUSAND),
                        2
                );

        long totalDowntimeSeconds = DowntimeCalculator.calculateDowntimeSeconds(incidents, windowStart, windowEnd);

        return new ServiceAnalyticsResponse.IncidentStats(
                totalInWindow,
                openCount,
                resolvedInWindow,
                mttrSeconds,
                totalDowntimeSeconds
        );
    }

    private List<ServiceAnalyticsResponse.TimeSeriesBucket> buildTimeSeries(
            List<HealthCheckSample> sortedSamples,
            Instant windowStart,
            Instant windowEnd,
            int bucketCount
    ) {
        Instant[] boundaries = computeBucketBoundaries(windowStart, windowEnd, bucketCount);
        BucketAccumulator[] accumulators = new BucketAccumulator[bucketCount];
        for (int i = 0; i < bucketCount; i++) {
            accumulators[i] = new BucketAccumulator();
        }

        int bucketIdx = 0;
        for (HealthCheckSample sample : sortedSamples) {
            Instant ts = sample.checkedAt();
            if (ts == null || ts.isBefore(windowStart) || ts.isAfter(windowEnd)) {
                continue;
            }
            while (bucketIdx < bucketCount - 1 && !ts.isBefore(boundaries[bucketIdx + 1])) {
                bucketIdx++;
            }
            accumulators[bucketIdx].record(sample);
        }

        List<ServiceAnalyticsResponse.TimeSeriesBucket> series = new ArrayList<>(bucketCount);
        for (int i = 0; i < bucketCount; i++) {
            series.add(accumulators[i].toBucket(boundaries[i], boundaries[i + 1]));
        }
        return series;
    }

    private static Instant[] computeBucketBoundaries(Instant windowStart, Instant windowEnd, int bucketCount) {
        Duration totalDuration = Duration.between(windowStart, windowEnd);
        BigInteger totalNanos = BigInteger.valueOf(totalDuration.getSeconds())
                .multiply(NANOS_PER_SECOND)
                .add(BigInteger.valueOf(totalDuration.getNano()));
        BigInteger bucketsBig = BigInteger.valueOf(bucketCount);

        Instant[] boundaries = new Instant[bucketCount + 1];
        boundaries[0] = windowStart;
        boundaries[bucketCount] = windowEnd;
        for (int i = 1; i < bucketCount; i++) {
            long offsetNanos = totalNanos.multiply(BigInteger.valueOf(i))
                    .divide(bucketsBig)
                    .longValueExact();
            boundaries[i] = windowStart.plusNanos(offsetNanos);
        }
        return boundaries;
    }

    private static List<HealthCheckSample> ensureChronologicalOrder(List<HealthCheckSample> samples) {
        if (samples == null || samples.size() <= 1) {
            return samples == null ? List.of() : samples;
        }
        boolean sorted = true;
        for (int i = 1; i < samples.size(); i++) {
            if (samples.get(i).checkedAt().isBefore(samples.get(i - 1).checkedAt())) {
                sorted = false;
                break;
            }
        }
        if (sorted) {
            return samples;
        }
        List<HealthCheckSample> copy = new ArrayList<>(samples);
        copy.sort(Comparator.comparing(HealthCheckSample::checkedAt));
        return copy;
    }

    private static double calculatePercentage(long numerator, long denominator) {
        return divideAndRound(BigDecimal.valueOf(numerator).multiply(HUNDRED), BigDecimal.valueOf(denominator), 2);
    }

    private static double calculateErrorRate(long errors, long total) {
        return divideAndRound(BigDecimal.valueOf(errors), BigDecimal.valueOf(total), 4);
    }

    private static double divideAndRound(BigDecimal numerator, BigDecimal denominator, int scale) {
        return numerator.divide(denominator, scale, RoundingMode.HALF_UP).doubleValue();
    }

    private static double roundDouble(double value, int scale) {
        return BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP).doubleValue();
    }

    private static final class BucketAccumulator {
        private long totalChecks = 0L;
        private long successChecks = 0L;
        private long latencySumMs = 0L;
        private final List<Long> successfulLatencies = new ArrayList<>();

        void record(HealthCheckSample sample) {
            totalChecks++;
            if (sample.result() == HealthCheckResult.SUCCESS) {
                successChecks++;
                long latency = Math.max(0L, sample.responseTimeMs());
                latencySumMs += latency;
                successfulLatencies.add(latency);
            }
        }

        ServiceAnalyticsResponse.TimeSeriesBucket toBucket(Instant bucketStart, Instant bucketEnd) {
            Double uptimePercent = totalChecks == 0L ? null : calculatePercentage(successChecks, totalChecks);
            Double avgLatencyMs = null;
            Double p95LatencyMs = null;
            if (!successfulLatencies.isEmpty()) {
                Collections.sort(successfulLatencies);
                avgLatencyMs = divideAndRound(
                        BigDecimal.valueOf(latencySumMs),
                        BigDecimal.valueOf(successfulLatencies.size()),
                        2
                );
                p95LatencyMs = roundDouble(
                        PercentileCalculator.calculatePercentile(successfulLatencies, 95.0),
                        2
                );
            }
            return new ServiceAnalyticsResponse.TimeSeriesBucket(
                    bucketStart,
                    bucketEnd,
                    totalChecks,
                    successChecks,
                    uptimePercent,
                    avgLatencyMs,
                    p95LatencyMs
            );
        }
    }
}

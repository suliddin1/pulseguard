package com.pulseguard.incident.service;

import com.pulseguard.healthcheck.model.HealthCheck;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.healthcheck.repository.HealthCheckRepository;
import com.pulseguard.incident.config.IncidentProperties;
import com.pulseguard.incident.metrics.IncidentMetrics;
import com.pulseguard.incident.model.Incident;
import com.pulseguard.incident.model.IncidentStatus;
import com.pulseguard.incident.model.IncidentType;
import com.pulseguard.incident.repository.IncidentRepository;
import com.pulseguard.realtime.event.IncidentChangedEvent;
import com.pulseguard.realtime.event.IncidentEventAction;
import com.pulseguard.realtime.event.RealtimeEventSupport;
import com.pulseguard.service.model.MonitoredService;
import com.pulseguard.notification.service.NotificationEnqueueException;
import com.pulseguard.notification.service.NotificationEnqueuer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional
public class IncidentDetectionServiceImpl implements IncidentDetectionService {

    private static final Logger log = LoggerFactory.getLogger(IncidentDetectionServiceImpl.class);

    private final IncidentRepository incidentRepository;
    private final HealthCheckRepository healthCheckRepository;
    private final IncidentProperties incidentProperties;
    private final IncidentMetrics incidentMetrics;
    private final NotificationEnqueuer notificationEnqueuer;
    private final AnomalyDetectionService anomalyDetectionService;
    private final ApplicationEventPublisher eventPublisher;

    public IncidentDetectionServiceImpl(
            IncidentRepository incidentRepository,
            HealthCheckRepository healthCheckRepository,
            IncidentProperties incidentProperties,
            IncidentMetrics incidentMetrics,
            NotificationEnqueuer notificationEnqueuer
    ) {
        this(incidentRepository, healthCheckRepository, incidentProperties, incidentMetrics, notificationEnqueuer, null, null);
    }

    public IncidentDetectionServiceImpl(
            IncidentRepository incidentRepository,
            HealthCheckRepository healthCheckRepository,
            IncidentProperties incidentProperties,
            IncidentMetrics incidentMetrics,
            NotificationEnqueuer notificationEnqueuer,
            AnomalyDetectionService anomalyDetectionService
    ) {
        this(incidentRepository, healthCheckRepository, incidentProperties, incidentMetrics, notificationEnqueuer, anomalyDetectionService, null);
    }

    @Autowired
    public IncidentDetectionServiceImpl(
            IncidentRepository incidentRepository,
            HealthCheckRepository healthCheckRepository,
            IncidentProperties incidentProperties,
            IncidentMetrics incidentMetrics,
            NotificationEnqueuer notificationEnqueuer,
            @Autowired(required = false) AnomalyDetectionService anomalyDetectionService,
            @Autowired(required = false) ApplicationEventPublisher eventPublisher
    ) {
        this.incidentRepository = incidentRepository;
        this.healthCheckRepository = healthCheckRepository;
        this.incidentProperties = incidentProperties;
        this.incidentMetrics = incidentMetrics;
        this.notificationEnqueuer = notificationEnqueuer;
        this.anomalyDetectionService = anomalyDetectionService;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public void evaluateCheck(MonitoredService service, HealthCheck healthCheck) {
        if (service == null || healthCheck == null) {
            return;
        }

        try {
            if (healthCheck.getResult() == HealthCheckResult.SUCCESS) {
                evaluateRecovery(service, healthCheck);
            } else {
                evaluateFailure(service, healthCheck);
            }
        } catch (NotificationEnqueueException ex) {
            incidentMetrics.recordProcessingFailure();
            log.error("Failed to enqueue notification for service '{}' (ID: {}): {}",
                    service.getName(), service.getId(), ex.getMessage(), ex);
            throw ex;
        } catch (Exception ex) {
            incidentMetrics.recordProcessingFailure();
            log.error("Failed to process incident evaluation for service '{}' (ID: {}): {}",
                    service.getName(), service.getId(), ex.getMessage(), ex);
        }

        if (anomalyDetectionService != null) {
            try {
                anomalyDetectionService.evaluateAnomalies(service, healthCheck);
            } catch (NotificationEnqueueException ex) {
                log.error("Failed to enqueue notification during anomaly detection for service '{}' (ID: {}): {}",
                        service.getName(), service.getId(), ex.getMessage(), ex);
                throw ex;
            } catch (Exception ex) {
                log.error("Failed to evaluate anomalies for service '{}' (ID: {}): {}",
                        service.getName(), service.getId(), ex.getMessage(), ex);
            }
        }
    }

    private List<HealthCheck> loadRecentChecks(UUID serviceId, int threshold) {
        if (threshold <= 10) {
            return healthCheckRepository.findTop10ByServiceIdOrderByCheckedAtDesc(serviceId);
        }
        return healthCheckRepository.findByServiceId(
                serviceId,
                org.springframework.data.domain.PageRequest.of(
                        0,
                        threshold,
                        org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "checkedAt")
                )
        ).getContent();
    }

    private void evaluateFailure(MonitoredService service, HealthCheck healthCheck) {
        UUID serviceId = service.getId();
        int threshold = incidentProperties.getConsecutiveFailuresThreshold();

        List<HealthCheck> recentChecks = loadRecentChecks(serviceId, threshold);

        int consecutiveFailures = 0;
        Instant firstFailureInStreak = healthCheck.getCheckedAt();
        for (HealthCheck check : recentChecks) {
            if (check.getResult() != HealthCheckResult.SUCCESS) {
                consecutiveFailures++;
                firstFailureInStreak = check.getCheckedAt();
            } else {
                break;
            }
        }

        log.debug("Service '{}' ({}) has {} consecutive failures (threshold: {})",
                service.getName(), serviceId, consecutiveFailures, threshold);

        Optional<Incident> openIncidentOpt = incidentRepository.findByServiceIdAndIncidentTypeAndStatus(
                serviceId, IncidentType.SERVICE_UNAVAILABLE, IncidentStatus.OPEN
        );

        if (openIncidentOpt.isPresent()) {
            Incident openIncident = openIncidentOpt.get();
            openIncident.recordOccurrence(healthCheck.getCheckedAt(), healthCheck.getErrorMessage());
            Incident saved = incidentRepository.save(openIncident);
            Incident effective = saved != null ? saved : openIncident;
            notificationEnqueuer.incidentOccurrence(openIncident);
            incidentMetrics.recordOccurrence();
            RealtimeEventSupport.publishAfterCommit(
                    eventPublisher,
                    IncidentChangedEvent.from(IncidentEventAction.OCCURRENCE, effective, service, healthCheck.getCheckedAt())
            );
            log.info("Recorded incident occurrence for service '{}' (Incident ID: {}). Count: {}",
                    service.getName(), openIncident.getId(), openIncident.getOccurrenceCount());
        } else if (consecutiveFailures >= threshold) {
            String summary = String.format("Service '%s' unavailable: %d consecutive health check failures",
                    service.getName(), consecutiveFailures);
            String details = healthCheck.getErrorMessage() != null
                    ? healthCheck.getErrorMessage()
                    : "Consecutive checks failed with status " + healthCheck.getResult();

            Incident newIncident = new Incident(
                    service,
                    IncidentType.SERVICE_UNAVAILABLE,
                    incidentProperties.getInitialSeverity(),
                    summary,
                    details,
                    firstFailureInStreak
            );

            // Reflect the full failure streak in the occurrence count
            for (int i = 1; i < consecutiveFailures; i++) {
                newIncident.recordOccurrence(healthCheck.getCheckedAt(), details);
            }

            try {
                Incident saved = incidentRepository.save(newIncident);
                Incident effective = saved != null ? saved : newIncident;
                notificationEnqueuer.incidentOpened(saved);
                incidentMetrics.recordCreated();
                RealtimeEventSupport.publishAfterCommit(
                        eventPublisher,
                        IncidentChangedEvent.from(IncidentEventAction.OPENED, effective, service, healthCheck.getCheckedAt())
                );
                log.warn("Created new incident for service '{}' (Incident ID: {}): severity={}, summary='{}'",
                        service.getName(), effective.getId(), effective.getSeverity(), effective.getSummary());
            } catch (DataIntegrityViolationException ex) {
                log.warn("Concurrent incident creation caught by unique constraint for service '{}', falling back to occurrence update",
                        service.getName());
            }
        }
    }

    private void evaluateRecovery(MonitoredService service, HealthCheck healthCheck) {
        UUID serviceId = service.getId();

        Optional<Incident> openIncidentOpt = incidentRepository.findByServiceIdAndIncidentTypeAndStatus(
                serviceId, IncidentType.SERVICE_UNAVAILABLE, IncidentStatus.OPEN
        );

        if (openIncidentOpt.isEmpty()) {
            return;
        }

        int recoveryThreshold = incidentProperties.getConsecutiveSuccessesThreshold();
        List<HealthCheck> recentChecks = loadRecentChecks(serviceId, recoveryThreshold);

        int consecutiveSuccesses = 0;
        for (HealthCheck check : recentChecks) {
            if (check.getResult() == HealthCheckResult.SUCCESS) {
                consecutiveSuccesses++;
            } else {
                break;
            }
        }

        log.debug("Service '{}' ({}) has {} consecutive successes for recovery (threshold: {})",
                service.getName(), serviceId, consecutiveSuccesses, recoveryThreshold);

        if (consecutiveSuccesses >= recoveryThreshold) {
            Incident openIncident = openIncidentOpt.get();
            String resolutionDetails = String.format(
                    "Service recovered after %d successful check(s). HTTP status: %s, latency: %dms",
                    consecutiveSuccesses,
                    healthCheck.getHttpStatusCode() != null ? healthCheck.getHttpStatusCode() : "N/A",
                    healthCheck.getResponseTimeMs()
            );

            openIncident.resolve(healthCheck.getCheckedAt(), resolutionDetails);
            Incident saved = incidentRepository.save(openIncident);
            Incident effective = saved != null ? saved : openIncident;
            notificationEnqueuer.incidentResolved(openIncident);
            incidentMetrics.recordResolved();
            RealtimeEventSupport.publishAfterCommit(
                    eventPublisher,
                    IncidentChangedEvent.from(IncidentEventAction.RESOLVED, effective, service, healthCheck.getCheckedAt())
            );

            log.info("Resolved incident for service '{}' (Incident ID: {}). Resolved at: {}",
                    service.getName(), openIncident.getId(), openIncident.getResolvedAt());
        } else {
            // Service still has an open SERVICE_UNAVAILABLE incident awaiting more consecutive successes
            service.updateStatus(com.pulseguard.service.model.ServiceStatus.UNHEALTHY);
        }
    }
}

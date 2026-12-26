package com.pulseguard.realtime;

import com.pulseguard.healthcheck.model.HealthCheck;
import com.pulseguard.healthcheck.model.HealthCheckResult;
import com.pulseguard.healthcheck.prober.HttpHealthProber;
import com.pulseguard.healthcheck.prober.ProbeResult;
import com.pulseguard.healthcheck.repository.HealthCheckRepository;
import com.pulseguard.healthcheck.service.HealthCheckExecutionServiceImpl;
import com.pulseguard.incident.config.AnomalyProperties;
import com.pulseguard.incident.config.IncidentProperties;
import com.pulseguard.incident.metrics.AnomalyMetrics;
import com.pulseguard.incident.metrics.IncidentMetrics;
import com.pulseguard.incident.model.Incident;
import com.pulseguard.incident.model.IncidentSeverity;
import com.pulseguard.incident.model.IncidentStatus;
import com.pulseguard.incident.model.IncidentType;
import com.pulseguard.incident.repository.IncidentRepository;
import com.pulseguard.incident.service.AnomalyDetectionServiceImpl;
import com.pulseguard.incident.service.IncidentDetectionServiceImpl;
import com.pulseguard.notification.service.NotificationEnqueuer;
import com.pulseguard.realtime.event.HealthCheckCompletedEvent;
import com.pulseguard.realtime.event.IncidentChangedEvent;
import com.pulseguard.realtime.event.IncidentEventAction;
import com.pulseguard.service.model.MonitoredService;
import com.pulseguard.service.model.ServiceStatus;
import com.pulseguard.service.repository.ServiceRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RealtimeEventPublishingUnitTest {

    @Mock
    private ServiceRepository serviceRepository;

    @Mock
    private HealthCheckRepository healthCheckRepository;

    @Mock
    private IncidentRepository incidentRepository;

    @Mock
    private HttpHealthProber httpHealthProber;

    @Mock
    private NotificationEnqueuer notificationEnqueuer;

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("HealthCheckExecutionServiceImpl publishes HealthCheckCompletedEvent strictly AFTER transaction commits")
    void healthCheckPublishesOnlyAfterCommit() {
        List<String> timeline = new ArrayList<>();
        List<Object> publishedEvents = new ArrayList<>();

        PlatformTransactionManager txManager = new RecordingTransactionManager(timeline);
        ApplicationEventPublisher publisher = event -> {
            timeline.add("event:" + event.getClass().getSimpleName());
            publishedEvents.add(event);
        };

        HealthCheckExecutionServiceImpl executionService = new HealthCheckExecutionServiceImpl(
                serviceRepository,
                healthCheckRepository,
                httpHealthProber,
                null,
                txManager,
                publisher
        );

        MonitoredService service = new MonitoredService("Auth API", null, "https://auth.example.com/health", 30, 3000);
        UUID serviceId = service.getId();

        when(serviceRepository.findById(serviceId)).thenReturn(Optional.of(service));
        when(serviceRepository.findWithLockById(serviceId)).thenReturn(Optional.of(service));
        when(httpHealthProber.probe(service.getUrl(), service.getTimeoutMs())).thenReturn(ProbeResult.success(42L, 200));
        when(healthCheckRepository.save(any(HealthCheck.class))).thenAnswer(inv -> inv.getArgument(0));

        executionService.executeHealthCheck(serviceId);

        assertThat(timeline).containsExactly("tx:begin", "tx:commit", "event:HealthCheckCompletedEvent");
        assertThat(publishedEvents).hasSize(1);
        HealthCheckCompletedEvent event = (HealthCheckCompletedEvent) publishedEvents.get(0);
        assertThat(event.serviceId()).isEqualTo(serviceId);
        assertThat(event.serviceName()).isEqualTo("Auth API");
        assertThat(event.serviceStatus()).isEqualTo(ServiceStatus.HEALTHY);
        assertThat(event.result()).isEqualTo(HealthCheckResult.SUCCESS);
        assertThat(event.responseTimeMs()).isEqualTo(42L);
        assertThat(event.httpStatusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("HealthCheckExecutionServiceImpl does NOT publish event when transaction rolls back")
    void healthCheckDoesNotPublishOnRollback() {
        List<String> timeline = new ArrayList<>();
        List<Object> publishedEvents = new ArrayList<>();

        PlatformTransactionManager txManager = new RecordingTransactionManager(timeline);
        ApplicationEventPublisher publisher = publishedEvents::add;

        HealthCheckExecutionServiceImpl executionService = new HealthCheckExecutionServiceImpl(
                serviceRepository,
                healthCheckRepository,
                httpHealthProber,
                null,
                txManager,
                publisher
        );

        MonitoredService service = new MonitoredService("Auth API", null, "https://auth.example.com/health", 30, 3000);
        UUID serviceId = service.getId();

        when(serviceRepository.findById(serviceId)).thenReturn(Optional.of(service));
        when(serviceRepository.findWithLockById(serviceId)).thenReturn(Optional.of(service));
        when(httpHealthProber.probe(service.getUrl(), service.getTimeoutMs())).thenReturn(ProbeResult.success(42L, 200));
        when(healthCheckRepository.save(any(HealthCheck.class))).thenThrow(new RuntimeException("DB write failed"));

        assertThatThrownBy(() -> executionService.executeHealthCheck(serviceId))
                .isInstanceOf(RuntimeException.class);

        assertThat(timeline).containsExactly("tx:begin", "tx:rollback");
        assertThat(publishedEvents).isEmpty();
    }

    @Test
    @DisplayName("AnomalyDetectionServiceImpl publishes IncidentChangedEvent with ESCALATED action when incident escalates")
    void anomalyServicePublishesEscalatedEvent() {
        List<IncidentChangedEvent> events = new ArrayList<>();
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof IncidentChangedEvent ice) {
                events.add(ice);
            }
        };

        AnomalyProperties props = new AnomalyProperties();
        props.setEnabled(true);
        props.setMinSamples(5);
        props.setLatencyThresholdMs(200);
        props.setCriticalLatencyThresholdMs(500);
        props.setConsecutiveBreachesThreshold(1);
        props.setEscalationConsecutiveBreachesThreshold(2);

        AnomalyDetectionServiceImpl anomalyService = new AnomalyDetectionServiceImpl(
                healthCheckRepository,
                incidentRepository,
                notificationEnqueuer,
                props,
                new AnomalyMetrics(null),
                new IncidentMetrics(null),
                publisher
        );

        MonitoredService service = new MonitoredService("Checkout API", null, "https://checkout.example.com", 30, 3000);
        Incident openWarning = new Incident(
                service, IncidentType.HIGH_LATENCY, IncidentSeverity.WARNING,
                "High latency", "Details", Instant.now().minusSeconds(120)
        );

        List<HealthCheck> slowChecks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            slowChecks.add(new HealthCheck(service, 650L, 200, HealthCheckResult.SUCCESS, null));
        }

        when(healthCheckRepository.findByServiceIdAndCheckedAtBetween(eq(service.getId()), any(), any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(slowChecks))
                .thenReturn(new PageImpl<>(List.of()));
        when(incidentRepository.findByServiceIdAndIncidentTypeAndStatus(
                service.getId(), IncidentType.HIGH_LATENCY, IncidentStatus.OPEN))
                .thenReturn(Optional.of(openWarning));
        when(incidentRepository.findByServiceIdAndIncidentTypeAndStatus(
                service.getId(), IncidentType.HIGH_ERROR_RATE, IncidentStatus.OPEN))
                .thenReturn(Optional.empty());
        when(incidentRepository.findByServiceIdAndIncidentTypeAndStatus(
                service.getId(), IncidentType.SERVICE_UNAVAILABLE, IncidentStatus.OPEN))
                .thenReturn(Optional.empty());
        when(incidentRepository.save(any(Incident.class))).thenAnswer(inv -> inv.getArgument(0));

        anomalyService.evaluateAnomalies(service, slowChecks.get(0));

        assertThat(events).hasSize(1);
        IncidentChangedEvent escalated = events.get(0);
        assertThat(escalated.action()).isEqualTo(IncidentEventAction.ESCALATED);
        assertThat(escalated.incidentId()).isEqualTo(openWarning.getId());
        assertThat(escalated.serviceId()).isEqualTo(service.getId());
        assertThat(escalated.serviceName()).isEqualTo("Checkout API");
        assertThat(escalated.incidentType()).isEqualTo(IncidentType.HIGH_LATENCY);
        assertThat(escalated.severity()).isEqualTo(IncidentSeverity.CRITICAL);
        assertThat(escalated.status()).isEqualTo(IncidentStatus.OPEN);
        assertThat(escalated.occurrenceCount()).isEqualTo(2L);
    }

    @Test
    @DisplayName("IncidentDetectionServiceImpl publishes OPENED event immediately when no transaction synchronization is active")
    void incidentDetectionPublishesWithoutTx() {
        List<IncidentChangedEvent> events = new ArrayList<>();
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof IncidentChangedEvent ice) {
                events.add(ice);
            }
        };

        IncidentProperties props = new IncidentProperties();
        props.setConsecutiveFailuresThreshold(1);
        props.setInitialSeverity(IncidentSeverity.CRITICAL);

        IncidentDetectionServiceImpl detectionService = new IncidentDetectionServiceImpl(
                incidentRepository,
                healthCheckRepository,
                props,
                new IncidentMetrics(null),
                notificationEnqueuer,
                null,
                publisher
        );

        MonitoredService service = new MonitoredService("Search API", null, "https://search.example.com", 30, 3000);
        HealthCheck failed = new HealthCheck(service, 100L, 500, HealthCheckResult.FAILURE, "Internal Error");

        when(healthCheckRepository.findTop10ByServiceIdOrderByCheckedAtDesc(service.getId()))
                .thenReturn(List.of(failed));
        when(incidentRepository.findByServiceIdAndIncidentTypeAndStatus(
                service.getId(), IncidentType.SERVICE_UNAVAILABLE, IncidentStatus.OPEN))
                .thenReturn(Optional.empty());
        when(incidentRepository.save(any(Incident.class))).thenAnswer(inv -> inv.getArgument(0));

        detectionService.evaluateCheck(service, failed);

        assertThat(events).hasSize(1);
        assertThat(events.get(0).action()).isEqualTo(IncidentEventAction.OPENED);
        assertThat(events.get(0).serviceName()).isEqualTo("Search API");
        assertThat(events.get(0).severity()).isEqualTo(IncidentSeverity.CRITICAL);
    }

    private static final class RecordingTransactionManager extends AbstractPlatformTransactionManager {
        private final List<String> timeline;

        RecordingTransactionManager(List<String> timeline) {
            this.timeline = timeline;
            setTransactionSynchronization(SYNCHRONIZATION_ALWAYS);
        }

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            timeline.add("tx:begin");
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            timeline.add("tx:commit");
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            timeline.add("tx:rollback");
        }
    }
}

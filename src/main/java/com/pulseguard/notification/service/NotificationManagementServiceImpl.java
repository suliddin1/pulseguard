package com.pulseguard.notification.service;

import com.pulseguard.common.exception.InvalidStateTransitionException;
import com.pulseguard.common.exception.ResourceNotFoundException;
import com.pulseguard.notification.dto.NotificationAttemptResponse;
import com.pulseguard.notification.dto.NotificationDetailResponse;
import com.pulseguard.notification.dto.NotificationResponse;
import com.pulseguard.notification.model.NotificationAttempt;
import com.pulseguard.notification.model.NotificationChannelType;
import com.pulseguard.notification.model.NotificationOutbox;
import com.pulseguard.notification.model.OutboxStatus;
import com.pulseguard.notification.repository.NotificationAttemptRepository;
import com.pulseguard.notification.repository.NotificationOutboxRepository;
import jakarta.persistence.criteria.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class NotificationManagementServiceImpl implements NotificationManagementService {

    private static final Logger log = LoggerFactory.getLogger(NotificationManagementServiceImpl.class);
    private static final int MAX_PAGE_SIZE = 100;
    private static final Sort DEFAULT_SORT = Sort.by(Sort.Direction.DESC, "createdAt");
    private static final java.util.Set<String> ALLOWED_SORT_FIELDS = java.util.Set.of(
            "id", "eventId", "channel", "eventType", "incidentId", "serviceId",
            "status", "attemptCount", "nextAttemptAt", "lastHttpStatus",
            "createdAt", "updatedAt", "deliveredAt"
    );

    private final NotificationOutboxRepository outboxRepository;
    private final NotificationAttemptRepository attemptRepository;
    private final Clock clock;

    public NotificationManagementServiceImpl(
            NotificationOutboxRepository outboxRepository,
            NotificationAttemptRepository attemptRepository
    ) {
        this(outboxRepository, attemptRepository, Clock.systemUTC());
    }

    @Autowired
    public NotificationManagementServiceImpl(
            NotificationOutboxRepository outboxRepository,
            NotificationAttemptRepository attemptRepository,
            @Autowired(required = false) Clock clock
    ) {
        this.outboxRepository = outboxRepository;
        this.attemptRepository = attemptRepository;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    public Page<NotificationResponse> getNotifications(
            OutboxStatus status,
            NotificationChannelType channel,
            UUID incidentId,
            Pageable pageable
    ) {
        Pageable effectivePageable = sanitizePageable(pageable);
        Specification<NotificationOutbox> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (channel != null) {
                predicates.add(cb.equal(root.get("channel"), channel));
            }
            if (incidentId != null) {
                predicates.add(cb.equal(root.get("incidentId"), incidentId));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        return outboxRepository.findAll(spec, effectivePageable).map(NotificationResponse::from);
    }

    @Override
    public NotificationDetailResponse getNotificationById(UUID id) {
        NotificationOutbox notification = outboxRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Notification", id));

        List<NotificationAttempt> attempts = attemptRepository.findByOutboxIdOrderByAttemptNumberAsc(id);
        List<NotificationAttemptResponse> attemptResponses = attempts.stream()
                .map(NotificationAttemptResponse::from)
                .toList();

        return NotificationDetailResponse.from(notification, attemptResponses);
    }

    @Override
    @Transactional
    public NotificationResponse retryNotification(UUID id) {
        Instant now = clock.instant();
        int updated = outboxRepository.resetDeadToPending(id, now, OutboxStatus.PENDING, OutboxStatus.DEAD);
        if (updated == 0) {
            NotificationOutbox existing = outboxRepository.findById(id)
                    .orElseThrow(() -> new ResourceNotFoundException("Notification", id));
            throw new InvalidStateTransitionException(
                    String.format(
                            "Notification '%s' cannot be retried from status %s; only DEAD notifications can be replayed",
                            id, existing.getStatus()
                    )
            );
        }

        // Clear prior attempt records so subsequent dispatch attempts starting at #1 do not collide with
        // the unique (outbox_id, attempt_number) constraint.
        outboxRepository.deleteAttemptsByOutboxId(id);

        NotificationOutbox replayed = outboxRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Notification", id));
        log.info("Replayed DEAD notification outbox entry '{}' back to PENDING", id);
        return NotificationResponse.from(replayed);
    }

    private Pageable sanitizePageable(Pageable pageable) {
        if (pageable == null || pageable.isUnpaged()) {
            return PageRequest.of(0, 20, DEFAULT_SORT);
        }
        for (Sort.Order order : pageable.getSort()) {
            if (!ALLOWED_SORT_FIELDS.contains(order.getProperty())) {
                throw new IllegalArgumentException("Unsupported sort property: '" + order.getProperty() + "'");
            }
        }
        int pageSize = Math.min(Math.max(1, pageable.getPageSize()), MAX_PAGE_SIZE);
        Sort sort = pageable.getSort().isSorted() ? pageable.getSort() : DEFAULT_SORT;
        return PageRequest.of(Math.max(0, pageable.getPageNumber()), pageSize, sort);
    }
}

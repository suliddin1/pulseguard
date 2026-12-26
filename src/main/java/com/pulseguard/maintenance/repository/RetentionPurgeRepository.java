package com.pulseguard.maintenance.repository;

import com.pulseguard.notification.model.OutboxStatus;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Portable, bounded batch deletion repository for retention housekeeping.
 *
 * <p>Uses standard JPQL ID selection with {@code setMaxResults} followed by a bulk {@code IN} delete
 * so that queries run identically on both PostgreSQL and H2 without database-specific syntax.
 */
@Repository
public class RetentionPurgeRepository {

    private final EntityManager entityManager;

    public RetentionPurgeRepository(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    /**
     * Deletes at most {@code batchSize} health check rows strictly older than {@code cutoff}.
     *
     * @return number of rows deleted in this batch
     */
    public int deleteHealthChecksBatch(Instant cutoff, int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        List<UUID> ids = entityManager.createQuery(
                        "SELECT h.id FROM HealthCheck h WHERE h.checkedAt < :cutoff ORDER BY h.checkedAt ASC",
                        UUID.class
                )
                .setParameter("cutoff", cutoff)
                .setMaxResults(batchSize)
                .getResultList();

        if (ids.isEmpty()) {
            return 0;
        }

        int deleted = entityManager.createQuery("DELETE FROM HealthCheck h WHERE h.id IN :ids")
                .setParameter("ids", ids)
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();
        return deleted;
    }

    /**
     * Deletes at most {@code batchSize} {@code DELIVERED} notification outbox rows older than {@code cutoff}.
     * {@code PENDING}, {@code PROCESSING}, and {@code DEAD} rows are never touched.
     * Child delivery attempts are removed automatically by {@code ON DELETE CASCADE}.
     *
     * @return number of outbox rows deleted in this batch
     */
    public int deleteDeliveredOutboxBatch(Instant cutoff, int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        List<UUID> ids = entityManager.createQuery(
                        "SELECT o.id FROM NotificationOutbox o "
                                + "WHERE o.status = :delivered "
                                + "AND COALESCE(o.deliveredAt, o.updatedAt) < :cutoff "
                                + "ORDER BY o.createdAt ASC",
                        UUID.class
                )
                .setParameter("delivered", OutboxStatus.DELIVERED)
                .setParameter("cutoff", cutoff)
                .setMaxResults(batchSize)
                .getResultList();

        if (ids.isEmpty()) {
            return 0;
        }

        int deleted = entityManager.createQuery(
                        "DELETE FROM NotificationOutbox o WHERE o.id IN :ids AND o.status = :delivered"
                )
                .setParameter("ids", ids)
                .setParameter("delivered", OutboxStatus.DELIVERED)
                .executeUpdate();
        entityManager.flush();
        entityManager.clear();
        return deleted;
    }
}

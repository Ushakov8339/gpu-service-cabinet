package edu.rutmiit.enterprise.gpuservice.repository;

import edu.rutmiit.enterprise.gpuservice.domain.OutboxEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, UUID> {
    @Query(value = """
            SELECT * FROM outbox_events
            WHERE published_at IS NULL AND next_attempt_at <= :now
            ORDER BY occurred_at, id LIMIT 50
            """, nativeQuery = true)
    List<OutboxEventEntity> pending(Instant now);

    long countByPublishedAtIsNull();

    @Query(value = "SELECT MIN(occurred_at) FROM outbox_events WHERE published_at IS NULL", nativeQuery = true)
    Instant oldestPending();

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE outbox_events SET attempt_count = attempt_count + 1, next_attempt_at = :next
            WHERE id = :id AND published_at IS NULL
            """, nativeQuery = true)
    int beginAttempt(UUID id, Instant next);

    @Modifying
    @Transactional
    @Query(value = "UPDATE outbox_events SET published_at = :now WHERE id = :id AND published_at IS NULL",
            nativeQuery = true)
    int markPublished(UUID id, Instant now);
}

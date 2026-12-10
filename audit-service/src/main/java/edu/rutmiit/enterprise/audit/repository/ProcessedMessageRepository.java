package edu.rutmiit.enterprise.audit.repository;

import edu.rutmiit.enterprise.audit.domain.ProcessedMessageEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.UUID;

public interface ProcessedMessageRepository extends JpaRepository<ProcessedMessageEntity, UUID> {
    @Modifying
    @Query(value = """
            INSERT INTO processed_messages(event_id, processed_at) VALUES (:eventId, :now)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int claim(UUID eventId, Instant now);
}

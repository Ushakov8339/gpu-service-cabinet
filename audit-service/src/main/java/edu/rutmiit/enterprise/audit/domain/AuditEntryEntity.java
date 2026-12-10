package edu.rutmiit.enterprise.audit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "audit_entries")
public class AuditEntryEntity {
    @Id
    private UUID id;

    @Column(name = "event_type", nullable = false, length = 120)
    private String eventType;

    @Column(nullable = false, length = 240)
    private String subject;

    @Column(name = "request_id", length = 64)
    private String requestId;

    @Column(length = 80)
    private String traceparent;

    @Column(name = "event_occurred_at", nullable = false)
    private Instant eventOccurredAt;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(nullable = false, columnDefinition = "text")
    private String payload;

    protected AuditEntryEntity() {
    }

    public AuditEntryEntity(UUID id, String eventType, String subject, String requestId, String traceparent,
            Instant eventOccurredAt, Instant receivedAt, String payload) {
        this.id = id;
        this.eventType = eventType;
        this.subject = subject;
        this.requestId = requestId;
        this.traceparent = traceparent;
        this.eventOccurredAt = eventOccurredAt;
        this.receivedAt = receivedAt;
        this.payload = payload;
    }

    public UUID getId() {
        return id;
    }

    public String getEventType() {
        return eventType;
    }

    public String getSubject() {
        return subject;
    }

    public String getRequestId() {
        return requestId;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }
}

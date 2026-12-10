package edu.rutmiit.enterprise.events;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Конверт события: стабильный eventId сохраняется при повторной публикации,
 * а requestId и traceparent хранят контекст исходной HTTP-операции отдельно
 * от новой трассы публикации.
 */
public record EventEnvelope(UUID eventId, String eventType, String eventVersion,
        Instant occurredAt, String subject, String requestId, String traceparent,
        Map<String, Object> data) {
    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt");
        requireText(eventType, 120, "eventType");
        requireText(eventVersion, 20, "eventVersion");
        requireText(subject, 240, "subject");
        UUID.fromString(Objects.requireNonNull(requestId, "requestId"));
        if (traceparent != null && !traceparent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]")) {
            throw new IllegalArgumentException("Некорректный исходный traceparent");
        }
        data = Map.copyOf(Objects.requireNonNull(data, "data"));
    }

    private static void requireText(String value, int max, String name) {
        if (value == null || value.isBlank() || value.length() > max) {
            throw new IllegalArgumentException("Некорректное поле " + name);
        }
    }
}

package edu.rutmiit.enterprise.gpuservice.service;

import edu.rutmiit.enterprise.events.EventEnvelope;
import edu.rutmiit.enterprise.events.EventTypes;
import edu.rutmiit.enterprise.gpuservice.domain.OutboxEventEntity;
import edu.rutmiit.enterprise.gpuservice.domain.RepairRequestEntity;
import edu.rutmiit.enterprise.gpuservice.repository.OutboxEventRepository;
import io.micrometer.tracing.Tracer;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Событие создается только внутри транзакции вызывающего сервиса: заявка и строка Outbox
 * фиксируются вместе, поэтому брокер не может получить событие без сохраненной заявки.
 */
@Component
public class RepairRequestEvents {
    private final OutboxEventRepository outbox;
    private final ObjectMapper json;
    private final Tracer tracer;

    public RepairRequestEvents(OutboxEventRepository outbox, ObjectMapper json, Tracer tracer) {
        this.outbox = outbox;
        this.json = json;
        this.tracer = tracer;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(RepairRequestEntity repair) {
        String requestId = MDC.get("requestId");
        if (requestId == null) {
            requestId = UUID.randomUUID().toString();
        }
        String sourceTrace = null;
        if (tracer.currentSpan() != null) {
            var context = tracer.currentSpan().context();
            sourceTrace = "00-" + context.traceId() + "-" + context.spanId()
                    + (Boolean.TRUE.equals(context.sampled()) ? "-01" : "-00");
        }
        Instant now = Instant.now();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("repairId", repair.getId().toString());
        data.put("clientName", repair.getClientName());
        data.put("gpuModel", repair.getGpuModel());
        data.put("issueDescription", repair.getIssueDescription());
        data.put("priority", repair.getPriority().name());
        data.put("status", repair.getStatus().name());
        data.put("createdAt", repair.getCreatedAt().toString());

        EventEnvelope event = new EventEnvelope(UUID.randomUUID(), EventTypes.REPAIR_REQUEST_CREATED, "1.0", now,
                "repair/" + repair.getId(), requestId, sourceTrace, data);
        outbox.save(new OutboxEventEntity(event.eventId(), event.eventType(), event.eventType(),
                json.writeValueAsString(event), now));
    }
}

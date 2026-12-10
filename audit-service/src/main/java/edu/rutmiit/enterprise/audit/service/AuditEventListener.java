package edu.rutmiit.enterprise.audit.service;

import edu.rutmiit.enterprise.audit.domain.AuditEntryEntity;
import edu.rutmiit.enterprise.audit.repository.AuditEntryRepository;
import edu.rutmiit.enterprise.audit.repository.ProcessedMessageRepository;
import edu.rutmiit.enterprise.events.EventEnvelope;
import edu.rutmiit.enterprise.events.EventTypes;
import edu.rutmiit.enterprise.events.MessagingTopology;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/**
 * Потребитель с Inbox: сначала атомарно занимается eventId, затем пишется аудит-запись.
 * Ошибки валидации не повторяются, а уходят в DLQ через retry-политику слушателя.
 */
@Component
public class AuditEventListener {
    private static final Logger log = LoggerFactory.getLogger(AuditEventListener.class);
    private final AuditEntryRepository entries;
    private final ProcessedMessageRepository inbox;
    private final ObjectMapper json;
    private final MeterRegistry meters;

    public AuditEventListener(AuditEntryRepository entries, ProcessedMessageRepository inbox,
                              ObjectMapper json, MeterRegistry meters) {
        this.entries = entries;
        this.inbox = inbox;
        this.json = json;
        this.meters = meters;
    }

    @Transactional
    @RabbitListener(queues = MessagingTopology.AUDIT_QUEUE)
    public void consume(Message message) {
        meters.counter("gpu.audit.attempts").increment();
        if (!"application/json".equals(message.getMessageProperties().getContentType())
                || message.getBody().length > 65536) {
            throw new IllegalArgumentException("Ожидается JSON до 64 КиБ");
        }
        EventEnvelope event = json.readerFor(EventEnvelope.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .readValue(message.getBody());
        validateRepairCreated(event);

        String oldRequestId = MDC.get("requestId");
        MDC.put("requestId", event.requestId());
        try {
            boolean duplicate = inbox.claim(event.eventId(), Instant.now()) == 0;
            if (!duplicate) {
                entries.saveAndFlush(new AuditEntryEntity(event.eventId(), event.eventType(), event.subject(),
                        event.requestId(), event.traceparent(), event.occurredAt(), Instant.now(),
                        new String(message.getBody(), StandardCharsets.UTF_8)));
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    meters.counter("gpu.audit.events", "result", duplicate ? "duplicate" : "processed").increment();
                    log.atInfo().addKeyValue("event", duplicate ? "audit.duplicate" : "audit.committed")
                            .addKeyValue("eventId", event.eventId()).addKeyValue("sourceRequestId", event.requestId())
                            .addKeyValue("sourceTraceparent", event.traceparent()).log("Обработка события завершена");
                }
            });
        } finally {
            if (oldRequestId == null) {
                MDC.remove("requestId");
            } else {
                MDC.put("requestId", oldRequestId);
            }
        }
    }

    private static void validateRepairCreated(EventEnvelope event) {
        if (!EventTypes.REPAIR_REQUEST_CREATED.equals(event.eventType()) || !"1.0".equals(event.eventVersion())) {
            throw new IllegalArgumentException("Неподдерживаемый тип или версия события");
        }
        UUID repairId = UUID.fromString(requiredText(event, "repairId"));
        requiredText(event, "clientName");
        requiredText(event, "gpuModel");
        requiredText(event, "priority");
        requiredText(event, "status");
        if (!event.subject().equals("repair/" + repairId)) {
            throw new IllegalArgumentException("subject не соответствует repairId");
        }
    }

    private static String requiredText(EventEnvelope event, String key) {
        Object value = event.data().get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("Отсутствует обязательное строковое поле " + key);
        }
        return text;
    }
}

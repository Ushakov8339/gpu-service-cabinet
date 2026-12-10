package edu.rutmiit.enterprise.audit;

import edu.rutmiit.enterprise.audit.repository.AuditEntryRepository;
import edu.rutmiit.enterprise.audit.repository.ProcessedMessageRepository;
import edu.rutmiit.enterprise.audit.service.AuditEventListener;
import edu.rutmiit.enterprise.events.EventEnvelope;
import edu.rutmiit.enterprise.events.EventTypes;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "management.server.port=0",
        "spring.rabbitmq.listener.simple.auto-startup=false"
})
@Testcontainers(disabledWithoutDocker = true)
class AuditInboxTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.6-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    AuditEventListener listener;
    @Autowired
    AuditEntryRepository entries;
    @Autowired
    ProcessedMessageRepository inbox;
    @Autowired
    ObjectMapper json;

    @Test
    void duplicateDeliveryDoesNotCreateSecondAuditEntry() {
        UUID repairId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        Message message = message(event(repairId, eventId, EventTypes.REPAIR_REQUEST_CREATED));

        listener.consume(message);
        listener.consume(message);

        assertThat(entries.findAll()).hasSize(1);
        assertThat(inbox.findAll()).hasSize(1);
        assertThat(entries.findAll().getFirst().getSubject()).isEqualTo("repair/" + repairId);
    }

    @Test
    void unsupportedEventIsRejectedWithoutLocalEffect() {
        UUID repairId = UUID.randomUUID();
        EventEnvelope wrong = event(repairId, UUID.randomUUID(), "repair.request.updated.v1");

        assertThatThrownBy(() -> listener.consume(message(wrong))).isInstanceOf(IllegalArgumentException.class);
        assertThat(entries.findAll())
                .noneMatch(entry -> entry.getSubject().equals("repair/" + repairId));
    }

    private EventEnvelope event(UUID repairId, UUID eventId, String type) {
        return new EventEnvelope(eventId, type, "1.0", Instant.now(), "repair/" + repairId,
                UUID.randomUUID().toString(), null, Map.of(
                "repairId", repairId.toString(),
                "clientName", "Клиент аудита",
                "gpuModel", "RTX 4090",
                "issueDescription", "Не включается подсветка",
                "priority", "HIGH",
                "status", "NEW",
                "createdAt", Instant.now().toString()));
    }

    private Message message(EventEnvelope event) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType("application/json");
        properties.setContentEncoding("UTF-8");
        return new Message(json.writeValueAsString(event).getBytes(StandardCharsets.UTF_8), properties);
    }
}

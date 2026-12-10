package edu.rutmiit.enterprise.gpuservice.service;

import edu.rutmiit.enterprise.events.MessagingTopology;
import edu.rutmiit.enterprise.gpuservice.domain.OutboxEventEntity;
import edu.rutmiit.enterprise.gpuservice.repository.OutboxEventRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Фоновый издатель Outbox. Сеть не удерживает транзакцию БД, публикация подтверждается
 * брокером, а неуспешная попытка остается в таблице с нарастающей паузой.
 */
@Component
@ConditionalOnProperty(name = "app.outbox.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private final OutboxEventRepository repository;
    private final RabbitTemplate rabbit;
    private final ObservationRegistry observations;
    private final MeterRegistry meters;
    private final AtomicLong pendingCount = new AtomicLong(-1);
    private final AtomicReference<Instant> oldestPending = new AtomicReference<>();

    public OutboxRelay(OutboxEventRepository repository, RabbitTemplate rabbit,
                       ObservationRegistry observations, MeterRegistry meters) {
        this.repository = repository;
        this.rabbit = rabbit;
        this.observations = observations;
        this.meters = meters;
        Gauge.builder("gpu.outbox.pending", pendingCount,
                        value -> value.get() < 0 ? Double.NaN : value.get())
                .register(meters);
        Gauge.builder("gpu.outbox.oldest.age", oldestPending, value -> {
            if (pendingCount.get() < 0) {
                return Double.NaN;
            }
            Instant oldest = value.get();
            return oldest == null ? 0 : Math.max(0, Duration.between(oldest, Instant.now()).toMillis() / 1000.0);
        }).baseUnit("seconds").register(meters);
    }

    @Scheduled(fixedDelayString = "${app.outbox.fixed-delay:1000}")
    public void publishBatch() {
        for (OutboxEventEntity event : repository.pending(Instant.now())) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            Observation.createNotStarted("outbox.publish", observations)
                    .observe(() -> publishOne(event.getId()));
        }
        oldestPending.set(repository.oldestPending());
        pendingCount.set(repository.countByPublishedAtIsNull());
    }

    public void publishOne(UUID eventId) {
        OutboxEventEntity event = repository.findById(eventId).orElseThrow();
        if (event.getPublishedAt() != null) {
            return;
        }
        long delaySeconds = Math.min(30, 1L << Math.min(event.getAttemptCount(), 5));
        if (repository.beginAttempt(eventId, Instant.now().plusSeconds(delaySeconds)) == 0) {
            return;
        }
        try {
            CorrelationData correlation = new CorrelationData(eventId.toString());
            rabbit.convertAndSend(MessagingTopology.DOMAIN_EXCHANGE, event.getRoutingKey(), event.getPayload(),
                    message -> {
                        var properties = message.getMessageProperties();
                        properties.setContentType("application/json");
                        properties.setContentEncoding("UTF-8");
                        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                        properties.setMessageId(eventId.toString());
                        return message;
                    }, correlation);
            var confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
            if (!confirm.ack() || correlation.getReturned() != null) {
                throw new IllegalStateException("Публикация не подтверждена или сообщение возвращено");
            }
            repository.markPublished(eventId, Instant.now());
            meters.counter("gpu.outbox.publications", "result", "confirmed").increment();
            log.atInfo().addKeyValue("event", "outbox.published").addKeyValue("eventId", eventId)
                    .log("Брокер подтвердил публикацию");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            meters.counter("gpu.outbox.publications", "result", "retry").increment();
            log.atWarn().addKeyValue("event", "outbox.retry").addKeyValue("eventId", eventId)
                    .addKeyValue("failureType", failure.getClass().getSimpleName())
                    .addKeyValue("nextDelaySeconds", delaySeconds).log("Публикация будет повторена");
        }
    }
}

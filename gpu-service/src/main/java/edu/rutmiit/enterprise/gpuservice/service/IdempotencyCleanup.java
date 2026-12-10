package edu.rutmiit.enterprise.gpuservice.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Удаляет только давно истёкшие ключи: сутки после expires_at ответ ещё отдаётся как 410,
 * чтобы клиент не принял повтор за новое намерение.
 */
@Component
public class IdempotencyCleanup {
    private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanup.class);
    private final JdbcTemplate jdbc;
    private final Counter purged;

    public IdempotencyCleanup(JdbcTemplate jdbc, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.purged = registry.counter("gpu.idempotency.purged");
    }

    @Scheduled(fixedDelayString = "${app.idempotency.cleanup-delay:3600000}")
    public void purge() {
        int removed = jdbc.update("""
                DELETE FROM idempotency_keys
                WHERE expires_at < clock_timestamp() - INTERVAL '7 days'
                """);
        if (removed > 0) {
            purged.increment(removed);
            log.atInfo().addKeyValue("event", "idempotency.purged")
                    .addKeyValue("removed", removed).log("Удалены просроченные ключи идемпотентности");
        }
    }
}

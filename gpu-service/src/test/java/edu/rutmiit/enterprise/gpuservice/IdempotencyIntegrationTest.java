package edu.rutmiit.enterprise.gpuservice;

import edu.rutmiit.enterprise.gpuservice.api.ApiException;
import edu.rutmiit.enterprise.gpuservice.api.CreateRepairRequest;
import edu.rutmiit.enterprise.gpuservice.api.RepairResponse;
import edu.rutmiit.enterprise.gpuservice.service.IdempotentRepairService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {"management.server.port=0", "app.outbox.enabled=false"})
@ActiveProfiles("session-auth")
@Testcontainers(disabledWithoutDocker = true)
class IdempotencyIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.6-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    IdempotentRepairService service;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void sameKeyReplaysSnapshotWithoutCreatingAnotherRequest() {
        UUID key = UUID.randomUUID();
        String client = "Повтор " + key;
        var first = service.create("operator", key, request(client));
        var repeat = service.create("operator", key, new CreateRepairRequest(
                " " + client + " ", "RTX 3080", "  Артефакты на экране ", "normal"));

        assertThat(first.replayed()).isFalse();
        assertThat(repeat.replayed()).isTrue();
        assertThat(repeat.response()).isEqualTo(first.response());
        assertThat(countRequests(client)).isEqualTo(1);
    }

    @Test
    void changedPayloadIsRejectedWithoutAnotherEffect() {
        UUID key = UUID.randomUUID();
        service.create("operator", key, request("Первый " + key));

        assertThatThrownBy(() -> service.create("operator", key, new CreateRepairRequest(
                "Другой " + key, "RTX 3080", "Артефакты на экране", "NORMAL")))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT));
        assertThat(countRequests("Другой " + key)).isZero();
    }

    @Test
    void keyIsScopedByPrincipal() {
        UUID key = UUID.randomUUID();
        String client = "Общий ключ " + key;

        var first = service.create("operator-a", key, request(client));
        var second = service.create("operator-b", key, request(client));

        assertThat(second.replayed()).isFalse();
        assertThat(second.response().id()).isNotEqualTo(first.response().id());
        assertThat(countRequests(client)).isEqualTo(2);
    }

    @Test
    void expiredKeyIsNotSilentlyReused() {
        UUID key = UUID.randomUUID();
        String client = "Просроченный " + key;
        service.create("operator", key, request(client));
        jdbc.update("update idempotency_keys set expires_at = clock_timestamp() - interval '1 second'"
                + " where operation_key = ?", key);

        assertThatThrownBy(() -> service.create("operator", key, request(client)))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.getStatus()).isEqualTo(HttpStatus.GONE));
        assertThat(countRequests(client)).isEqualTo(1);
    }

    @Test
    void outerRollbackRemovesBothRequestAndKey() {
        UUID key = UUID.randomUUID();
        String client = "Откат " + key;

        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(status -> {
            service.create("operator", key, request(client));
            throw new IllegalStateException("Отказ до фиксации");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(countRequests(client)).isZero();
        assertThat(countKeys(key)).isZero();
        assertThat(service.create("operator", key, request(client)).replayed()).isFalse();
    }

    @Test
    void concurrentDuplicatesCreateOneRequest() throws Exception {
        UUID key = UUID.randomUUID();
        String client = "Параллель " + key;
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return service.create("operator", key, request(client)).response().id();
            });
            var second = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                try {
                    return service.create("operator", key, request(client)).response().id();
                } catch (ApiException conflict) {
                    return null;
                }
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            UUID firstId = first.get(10, TimeUnit.SECONDS);
            UUID secondId = second.get(10, TimeUnit.SECONDS);

            assertThat(countRequests(client)).isEqualTo(1);
            if (secondId != null) {
                assertThat(secondId).isEqualTo(firstId);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private CreateRepairRequest request(String client) {
        return new CreateRepairRequest(client, "RTX 3080", "Артефакты на экране", "NORMAL");
    }

    private int countRequests(String client) {
        return jdbc.queryForObject("select count(*) from repair_requests where client_name = ?",
                Integer.class, client);
    }

    private int countKeys(UUID key) {
        return jdbc.queryForObject("select count(*) from idempotency_keys where operation_key = ?",
                Integer.class, key);
    }
}

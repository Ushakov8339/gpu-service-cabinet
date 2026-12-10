package edu.rutmiit.enterprise.gpuservice;

import edu.rutmiit.enterprise.gpuservice.api.CreateRepairRequest;
import edu.rutmiit.enterprise.gpuservice.service.RepairRequestService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {"management.server.port=0", "app.outbox.enabled=false"})
@ActiveProfiles("session-auth")
@Testcontainers(disabledWithoutDocker = true)
class OutboxTransactionalTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.6-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    RepairRequestService service;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void requestAndOutboxRowAreCommittedTogether() {
        String client = "Атомарность " + UUID.randomUUID();
        service.create(request(client));

        assertThat(count("select count(*) from repair_requests where client_name = ?", client)).isEqualTo(1);
        assertThat(count("select count(*) from outbox_events where payload like ?", "%" + client + "%"))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "select event_type from outbox_events where payload like ?", String.class, "%" + client + "%"))
                .isEqualTo("repair.request.created.v1");
    }

    @Test
    void rollbackRemovesBothRequestAndOutboxRow() {
        String client = "Откат outbox " + UUID.randomUUID();
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(status -> {
            service.create(request(client));
            throw new IllegalStateException("Отказ до фиксации");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(count("select count(*) from repair_requests where client_name = ?", client)).isZero();
        assertThat(count("select count(*) from outbox_events where payload like ?", "%" + client + "%")).isZero();
    }

    private CreateRepairRequest request(String client) {
        return new CreateRepairRequest(client, "RTX 4090", "Не включается подсветка", "HIGH");
    }

    private int count(String sql, String parameter) {
        return jdbc.queryForObject(sql, Integer.class, parameter);
    }
}

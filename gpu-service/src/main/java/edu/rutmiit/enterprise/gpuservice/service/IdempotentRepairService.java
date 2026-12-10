package edu.rutmiit.enterprise.gpuservice.service;

import edu.rutmiit.enterprise.gpuservice.api.ApiException;
import edu.rutmiit.enterprise.gpuservice.api.CreateRepairRequest;
import edu.rutmiit.enterprise.gpuservice.api.RepairResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/**
 * Ключ идемпотентности, создание заявки и снимок ответа живут в одной локальной транзакции.
 * Повтор с тем же ключом возвращает сохранённый ответ, изменённое тело отклоняется.
 */
@Service
public class IdempotentRepairService {
    private static final String OPERATION = "create-repair-v1";

    private final JdbcTemplate jdbc;
    private final RepairRequestService repairs;
    private final ObjectMapper json;

    public IdempotentRepairService(JdbcTemplate jdbc, RepairRequestService repairs, ObjectMapper json) {
        this.jdbc = jdbc;
        this.repairs = repairs;
        this.json = json;
    }

    public record Result(RepairResponse response, boolean replayed) {
    }

    private record Stored(String fingerprint, String state, UUID repairId, String body, boolean expired) {
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 5)
    public Result create(String principal, UUID key, CreateRepairRequest request) {
        if (principal == null || principal.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "В токене отсутствует идентификатор пользователя");
        }
        // Ожидание конкурирующей транзакции ограничено и не превращается в зависший запрос.
        jdbc.execute("SET LOCAL lock_timeout = '1000ms'");
        jdbc.execute("SET LOCAL statement_timeout = '2000ms'");
        String fingerprint = fingerprint(request);
        int claimed;
        try {
            claimed = jdbc.update("""
                    INSERT INTO idempotency_keys(principal_id, operation, operation_key, request_fingerprint, state)
                    VALUES (?, ?, ?, ?, 'IN_PROGRESS') ON CONFLICT DO NOTHING
                    """, principal, OPERATION, key, fingerprint);
        } catch (DataAccessException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql && "55P03".equals(sql.getSQLState())) {
                throw new ApiException(HttpStatus.CONFLICT,
                        "Конкурирующая команда ещё выполняется; повторите тот же ключ позже");
            }
            throw failure;
        }
        if (claimed == 0) {
            Stored stored = jdbc.queryForObject("""
                    SELECT request_fingerprint, state, repair_id, response_json,
                           expires_at <= clock_timestamp() AS expired
                    FROM idempotency_keys
                    WHERE principal_id = ? AND operation = ? AND operation_key = ?
                    """, (row, index) -> new Stored(row.getString("request_fingerprint"), row.getString("state"),
                    row.getObject("repair_id", UUID.class), row.getString("response_json"), row.getBoolean("expired")),
                    principal, OPERATION, key);
            if (stored == null) {
                throw new IllegalStateException("Запись ключа не найдена после конфликта");
            }
            if (stored.expired()) {
                throw new ApiException(HttpStatus.GONE, "Срок ключа истёк; состояние операции нужно согласовать");
            }
            if (!stored.fingerprint().equals(fingerprint)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "Ключ уже использован с другим телом запроса");
            }
            if (!stored.state().equals("COMPLETED")) {
                throw new ApiException(HttpStatus.CONFLICT, "Команда с этим ключом ещё выполняется");
            }
            return new Result(json.readValue(stored.body(), RepairResponse.class), true);
        }

        // REQUIRED у RepairRequestService присоединяется к этой же локальной транзакции PostgreSQL.
        RepairResponse response = repairs.create(request);
        int completed = jdbc.update("""
                UPDATE idempotency_keys SET state = 'COMPLETED', repair_id = ?, response_json = ?
                WHERE principal_id = ? AND operation = ? AND operation_key = ?
                """, response.id(), json.writeValueAsString(response), principal, OPERATION, key);
        if (completed != 1) {
            throw new IllegalStateException("Не удалось сохранить результат команды");
        }
        return new Result(response, false);
    }

    /** Нормализует входные данные перед расчётом отпечатка, чтобы пробелы не создавали новый ключ. */
    static String fingerprint(CreateRepairRequest request) {
        String canonical = request.clientName().trim() + "\n"
                + request.gpuModel().trim() + "\n"
                + request.issueDescription().trim() + "\n"
                + request.priority().trim().toUpperCase(Locale.ROOT);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK обязан предоставлять SHA-256", impossible);
        }
    }
}

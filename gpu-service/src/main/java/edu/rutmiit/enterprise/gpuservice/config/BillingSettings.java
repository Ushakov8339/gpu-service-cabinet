package edu.rutmiit.enterprise.gpuservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Политика вызова внутреннего сервиса смет: тайм-ауты, бюджет времени и параметры повтора.
 */
@ConfigurationProperties("app.billing")
public record BillingSettings(String baseUrl, Duration connectTimeout, Duration readTimeout,
        Duration budget, Duration reserve, int maxAttempts, Duration initialWait, Duration maxWait,
        double jitter) {
    public BillingSettings {
        if (baseUrl == null || connectTimeout == null || readTimeout == null || budget == null
                || reserve == null || initialWait == null || maxWait == null) {
            throw new IllegalArgumentException("Все параметры клиента смет обязательны");
        }
        if (connectTimeout.isNegative() || connectTimeout.isZero()
                || readTimeout.isNegative() || readTimeout.isZero()
                || budget.isNegative() || budget.isZero() || reserve.isNegative()
                || initialWait.isNegative() || maxWait.compareTo(initialWait) < 0
                || maxAttempts < 1 || maxAttempts > 2 || !Double.isFinite(jitter) || jitter < 0 || jitter > 1) {
            throw new IllegalArgumentException("Некорректная политика вызова сервиса смет");
        }
    }

    /** Консервативный допуск одной попытки: connect + read. */
    public Duration attemptAllowance() {
        return connectTimeout.plus(readTimeout);
    }
}

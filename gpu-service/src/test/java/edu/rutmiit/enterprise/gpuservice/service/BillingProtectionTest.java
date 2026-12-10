package edu.rutmiit.enterprise.gpuservice.service;

import edu.rutmiit.enterprise.gpuservice.api.EstimateResponse;
import edu.rutmiit.enterprise.gpuservice.config.BillingSettings;
import edu.rutmiit.enterprise.gpuservice.config.ResilienceSettings;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BillingProtectionTest {
    private static final UUID REPAIR_ID = UUID.randomUUID();

    private final BillingSettings billing = new BillingSettings("http://localhost:1",
            Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(5),
            Duration.ofMillis(300), 2, Duration.ofMillis(150), Duration.ofSeconds(1), 0.5);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private BillingProtection protection(ResilienceSettings settings) {
        var retry = new BillingRetry(billing, registry, System::nanoTime,
                new RetryDelay(billing, Clock.systemUTC(), () -> 0.5));
        return new BillingProtection(retry, settings, registry);
    }

    private ResilienceSettings settings(int window, int minCalls, int slots, int limit) {
        return new ResilienceSettings(window, minCalls, 50f, Duration.ofSeconds(1), 1, slots, limit, Duration.ofSeconds(1));
    }

    @Test
    void dependencyFailureBecomesPartialResult() {
        var protection = protection(settings(10, 5, 4, 10));
        var response = protection.execute(REPAIR_ID, () -> {
            throw HttpServerErrorException.create(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "down", null, null, null);
        });
        assertThat(response.degraded()).isTrue();
        assertThat(response.reason()).isEqualTo("DEPENDENCY_UNAVAILABLE");
        assertThat(response.parts()).isEmpty();
        assertThat(registry.counter("gpu.billing.results", "outcome", "DEPENDENCY_UNAVAILABLE").count())
                .isEqualTo(1.0);
    }

    @Test
    void authenticationErrorIsNotMaskedAsDegradation() {
        var protection = protection(settings(10, 5, 4, 10));
        assertThatThrownBy(() -> protection.execute(REPAIR_ID, () -> {
            throw HttpClientErrorException.create(
                    org.springframework.http.HttpStatus.UNAUTHORIZED, "no", null, null, null);
        })).isInstanceOf(HttpClientErrorException.class);
        assertThat(registry.counter("gpu.billing.results", "outcome", "DEPENDENCY_UNAVAILABLE").count())
                .isZero();
    }

    @Test
    void breakerOpensAfterThresholdAndReturnsCircuitOpen() {
        var protection = protection(settings(4, 4, 4, 100));
        for (int i = 0; i < 4; i++) {
            assertThat(protection.execute(REPAIR_ID, () -> {
                throw HttpServerErrorException.create(
                        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "down", null, null, null);
            }).degraded()).isTrue();
        }
        var response = protection.execute(REPAIR_ID,
                () -> new EstimateResponse(REPAIR_ID, List.of(), 0, 0));
        assertThat(response.degraded()).isTrue();
        assertThat(response.reason()).isEqualTo("CIRCUIT_OPEN");
        assertThat(protection.breaker().getState()).isEqualTo(io.github.resilience4j.circuitbreaker.CircuitBreaker.State.OPEN);
    }

    @Test
    void bulkheadRejectsCallsAboveTheLimit() throws Exception {
        var protection = protection(settings(10, 5, 1, 100));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var occupant = pool.submit(() -> protection.execute(REPAIR_ID, () -> {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return new EstimateResponse(REPAIR_ID, List.of(), 0, 0);
            }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

            var rejected = protection.execute(REPAIR_ID,
                    () -> new EstimateResponse(REPAIR_ID, List.of(), 0, 0));
            assertThat(rejected.degraded()).isTrue();
            assertThat(rejected.reason()).isEqualTo("CAPACITY_LIMIT");
            release.countDown();
            assertThat(occupant.get(5, TimeUnit.SECONDS).degraded()).isFalse();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void rateLimiterRejectsTheSecondCallInSamePeriod() {
        var protection = protection(settings(10, 5, 4, 1));
        assertThat(protection.execute(REPAIR_ID,
                () -> new EstimateResponse(REPAIR_ID, List.of(), 0, 0)).degraded()).isFalse();
        var rejected = protection.execute(REPAIR_ID,
                () -> new EstimateResponse(REPAIR_ID, List.of(), 0, 0));
        assertThat(rejected.degraded()).isTrue();
        assertThat(rejected.reason()).isEqualTo("RATE_LIMIT");
    }
}

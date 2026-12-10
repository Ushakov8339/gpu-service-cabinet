package edu.rutmiit.enterprise.gpuservice.service;

import edu.rutmiit.enterprise.gpuservice.api.EstimateResponse;
import edu.rutmiit.enterprise.gpuservice.config.ResilienceSettings;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Цепочка защиты вызова смет: RateLimiter -> Bulkhead -> CircuitBreaker -> Retry -> HTTP.
 * Локальные отказы лимитера и bulkhead не портят статистику выключателя, а слот
 * и разрешение выдаются на всю операцию вместе с ее повторами.
 */
@Component
@Profile("!session-auth")
public class BillingProtection {
    public enum Reason {
        CIRCUIT_OPEN, CAPACITY_LIMIT, RATE_LIMIT, DEPENDENCY_TIMEOUT, DEPENDENCY_UNAVAILABLE, BUDGET_EXHAUSTED
    }

    private static final Logger log = LoggerFactory.getLogger(BillingProtection.class);
    private final BillingRetry retry;
    private final CircuitBreaker breaker;
    private final Bulkhead bulkhead;
    private final RateLimiter limiter;
    private final Map<String, Counter> results;

    public BillingProtection(BillingRetry retry, ResilienceSettings settings, MeterRegistry registry) {
        this.retry = retry;
        breaker = CircuitBreaker.of("gpu-billing", CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(settings.windowSize())
                .minimumNumberOfCalls(settings.minimumCalls())
                .failureRateThreshold(settings.failureThreshold())
                .waitDurationInOpenState(settings.openWait())
                .permittedNumberOfCallsInHalfOpenState(settings.halfOpenCalls())
                .automaticTransitionFromOpenToHalfOpenEnabled(false)
                // Ошибки запроса и настройки не становятся ни успехами, ни отказами зависимости.
                .ignoreException(failure -> !dependencyFailure(failure)).build());
        bulkhead = Bulkhead.of("gpu-billing", BulkheadConfig.custom()
                .maxConcurrentCalls(settings.maxConcurrentCalls()).maxWaitDuration(Duration.ZERO).build());
        limiter = RateLimiter.of("gpu-billing", RateLimiterConfig.custom()
                .limitForPeriod(settings.limitForPeriod())
                .limitRefreshPeriod(settings.limitRefreshPeriod())
                .timeoutDuration(Duration.ZERO).build());

        var counters = new HashMap<String, Counter>();
        counters.put("success", registry.counter("gpu.billing.results", "outcome", "success"));
        for (Reason reason : Reason.values()) {
            counters.put(reason.name(), registry.counter("gpu.billing.results", "outcome", reason.name()));
        }
        results = Map.copyOf(counters);
        for (CircuitBreaker.State state : List.of(CircuitBreaker.State.CLOSED, CircuitBreaker.State.OPEN,
                CircuitBreaker.State.HALF_OPEN)) {
            Gauge.builder("gpu.billing.breaker.state", breaker, value -> value.getState() == state ? 1 : 0)
                    .tag("state", state.name().toLowerCase(Locale.ROOT)).register(registry);
        }
        Gauge.builder("gpu.billing.bulkhead.available", bulkhead,
                value -> value.getMetrics().getAvailableConcurrentCalls()).register(registry);
        breaker.getEventPublisher().onStateTransition(event -> {
            String from = event.getStateTransition().getFromState().name();
            String to = event.getStateTransition().getToState().name();
            registry.counter("gpu.billing.breaker.transitions", "from", from, "to", to).increment();
            log.atInfo().addKeyValue("event", "billing.breaker.transition")
                    .addKeyValue("from", from).addKeyValue("to", to)
                    .log("Изменилось состояние защиты смет");
        });
    }

    public EstimateResponse execute(UUID repairId, Supplier<EstimateResponse> request) {
        try {
            EstimateResponse response = limiter.executeSupplier(() -> bulkhead.executeSupplier(() ->
                    breaker.executeSupplier(() -> retry.execute(request))));
            results.get("success").increment();
            return response;
        } catch (RuntimeException failure) {
            Reason reason = reason(failure);
            if (reason == null) {
                throw failure;
            }
            results.get(reason.name()).increment();
            log.atWarn().addKeyValue("event", "billing.degraded")
                    .addKeyValue("reason", reason.name()).log("Смета временно недоступна");
            return EstimateResponse.degraded(repairId, reason.name());
        }
    }

    private static Reason reason(Throwable failure) {
        if (failure instanceof CallNotPermittedException) {
            return Reason.CIRCUIT_OPEN;
        }
        if (failure instanceof BulkheadFullException) {
            return Reason.CAPACITY_LIMIT;
        }
        if (failure instanceof RequestNotPermitted) {
            return Reason.RATE_LIMIT;
        }
        if (failure instanceof TimeBudget.Exhausted) {
            return Reason.BUDGET_EXHAUSTED;
        }
        if (!dependencyFailure(failure)) {
            return null;
        }
        return HttpFailures.result(failure).equals("timeout")
                ? Reason.DEPENDENCY_TIMEOUT : Reason.DEPENDENCY_UNAVAILABLE;
    }

    static boolean dependencyFailure(Throwable failure) {
        if (Thread.currentThread().isInterrupted()) {
            return false;
        }
        if (failure instanceof TimeBudget.Exhausted) {
            return true;
        }
        if (failure instanceof RestClientResponseException response) {
            return response.getStatusCode().is5xxServerError() || response.getStatusCode().value() == 429;
        }
        return HttpFailures.retryable(failure);
    }

    CircuitBreaker breaker() {
        return breaker;
    }

    Bulkhead bulkhead() {
        return bulkhead;
    }
}

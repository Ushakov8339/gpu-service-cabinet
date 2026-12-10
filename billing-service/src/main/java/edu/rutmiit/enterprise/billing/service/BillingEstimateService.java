package edu.rutmiit.enterprise.billing.service;

import edu.rutmiit.enterprise.billing.api.BillingEstimateController.EstimateResponse;
import edu.rutmiit.enterprise.billing.api.BillingEstimateController.RepairPart;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class BillingEstimateService {
    private static final Logger log = LoggerFactory.getLogger(BillingEstimateService.class);
    private final DiagnosticMode diagnostics;
    private final MeterRegistry registry;
    private final AtomicInteger active = new AtomicInteger();
    private final Map<String, Counter> estimates;
    private final Map<String, Timer> durations;

    public BillingEstimateService(DiagnosticMode diagnostics, MeterRegistry registry) {
        this.diagnostics = diagnostics;
        this.registry = registry;
        estimates = Map.of(
                "success", registry.counter("billing.estimates", "result", "success"),
                "failure", registry.counter("billing.estimates", "result", "failure"));
        durations = Map.of("success", timer("success"), "failure", timer("failure"));
        Gauge.builder("billing.active", active, AtomicInteger::get)
                .description("Currently executing estimate calculations")
                .register(registry);
    }

    private Timer timer(String result) {
        return Timer.builder("billing.processing")
                .description("Estimate calculation time, excluding HTTP and authentication")
                .tag("result", result)
                .serviceLevelObjectives(Duration.ofMillis(500), Duration.ofSeconds(1))
                .publishPercentileHistogram()
                .register(registry);
    }

    public EstimateResponse estimate(UUID repairId) {
        active.incrementAndGet();
        Timer.Sample sample = Timer.start(registry);
        String result = "failure";
        try {
            diagnostics.beforeCall();
            List<RepairPart> parts = List.of(
                    new RepairPart("Термопаста Arctic MX-4", 600),
                    new RepairPart("Вентилятор RTX 3080", 3500),
                    new RepairPart("Модуль GDDR6 2 ГБ", 8200));
            int laborCost = 1500;
            int total = laborCost + parts.stream().mapToInt(RepairPart::cost).sum();
            EstimateResponse response = new EstimateResponse(repairId, parts, laborCost, total);
            result = "success";
            log.atInfo().addKeyValue("event", "billing.estimate.completed")
                    .addKeyValue("outcome", result).log("Estimate completed");
            return response;
        } catch (RuntimeException failure) {
            log.atWarn().addKeyValue("event", "billing.estimate.failed")
                    .addKeyValue("outcome", result)
                    .addKeyValue("failureType", failure.getClass().getSimpleName())
                    .log("Estimate failed");
            throw failure;
        } finally {
            sample.stop(durations.get(result));
            estimates.get(result).increment();
            active.decrementAndGet();
        }
    }
}

package edu.rutmiit.enterprise.gpuservice.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class TimeBudgetTest {
    private final AtomicLong clock = new AtomicLong();

    @Test
    void secondAttemptFitsOnlyWhenFullAllowanceAndReserveRemain() {
        var budget = new TimeBudget(Duration.ofSeconds(5), clock::get);
        clock.set(Duration.ofMillis(100).toNanos());
        assertThat(budget.fits(Duration.ofSeconds(2), Duration.ofMillis(300), 150)).isTrue();
        clock.set(Duration.ofMillis(2_900).toNanos());
        assertThat(budget.fits(Duration.ofSeconds(2), Duration.ofMillis(300), 150)).isFalse();
    }

    @Test
    void pauseThatDoesNotFitIsRejected() {
        var budget = new TimeBudget(Duration.ofSeconds(5), clock::get);
        clock.set(Duration.ofMillis(2_000).toNanos());
        assertThat(budget.fits(Duration.ofSeconds(2), Duration.ofMillis(300), 900)).isFalse();
        assertThat(budget.fits(Duration.ofSeconds(2), Duration.ofMillis(300), 100)).isTrue();
    }
}

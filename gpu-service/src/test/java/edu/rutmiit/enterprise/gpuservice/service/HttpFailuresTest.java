package edu.rutmiit.enterprise.gpuservice.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

class HttpFailuresTest {
    @Test
    void timeoutsAndConnectionProblemsAreRetryable() {
        assertThat(HttpFailures.retryable(new HttpTimeoutException("read timeout"))).isTrue();
        assertThat(HttpFailures.retryable(new SocketTimeoutException("read"))).isTrue();
        assertThat(HttpFailures.retryable(new ConnectException("refused"))).isTrue();
    }

    @Test
    void onlyTransientHttpStatusesAreRetryable() {
        assertThat(HttpFailures.retryable(HttpServerErrorException.create(
                HttpStatus.SERVICE_UNAVAILABLE, "unavailable", null, null, null))).isTrue();
        assertThat(HttpFailures.retryable(HttpClientErrorException.create(
                HttpStatus.TOO_MANY_REQUESTS, "slow down", null, null, null))).isTrue();
        assertThat(HttpFailures.retryable(HttpServerErrorException.create(
                HttpStatus.INTERNAL_SERVER_ERROR, "boom", null, null, null))).isFalse();
        assertThat(HttpFailures.retryable(HttpClientErrorException.create(
                HttpStatus.UNAUTHORIZED, "no", null, null, null))).isFalse();
        assertThat(HttpFailures.result(HttpClientErrorException.create(
                HttpStatus.FORBIDDEN, "no", null, null, null))).isEqualTo("rejected");
    }

    @Test
    void causeChainIsInspectedInsteadOfMessageText() {
        var wrapped = new IllegalStateException("outer", new HttpTimeoutException("inner"));
        assertThat(HttpFailures.result(wrapped)).isEqualTo("timeout");
        assertThat(HttpFailures.retryable(wrapped)).isTrue();
    }
}

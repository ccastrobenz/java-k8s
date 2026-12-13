package dev.pulso.web;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.core.NestedRuntimeException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.UnknownContentTypeException;

final class WorkerClient {
    private final CircuitBreaker circuit;
    private final RestClient client;
    private final Meter.MeterProvider<Timer> requests;
    private final String track;

    WorkerClient(RestClient client, MeterRegistry registry, String track) {
        this.client = client;
        this.track = track;
        this.circuit = CircuitBreaker.of("pulso-worker-" + track, CircuitBreakerConfig.custom()
                .slidingWindowSize(3)
                .minimumNumberOfCalls(3)
                .failureRateThreshold(100)
                .waitDurationInOpenState(Duration.ofSeconds(8))
                .permittedNumberOfCallsInHalfOpenState(1)
                .recordResult(result -> result instanceof Sample sample && sample.heartbeat() == null)
                .build());
        this.requests = Timer.builder("pulso.worker.request")
                .description("Time spent querying the worker")
                .tag("track", track)
                .withRegistry(registry);
    }

    Result check() {
        long startedAt = System.nanoTime();
        Sample sample;
        try {
            sample = circuit.executeSupplier(this::fetchHeartbeat);
        } catch (CallNotPermittedException exception) {
            sample = new Sample(null, "circuit_open");
        }
        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);
        requests.withTags("outcome", sample.outcome()).record(elapsed);
        return new Result(sample.heartbeat(), elapsed.toMillis(), sample.outcome(), circuit.getState(), track);
    }

    private Sample fetchHeartbeat() {
        Heartbeat heartbeat = null;
        String outcome;
        try {
            heartbeat = client.get()
                    .uri("/api/heartbeat")
                    // Give the Kubernetes Service a new connection for each sample.
                    .header(HttpHeaders.CONNECTION, "close")
                    .retrieve()
                    .body(Heartbeat.class);
            if (heartbeat != null && heartbeat.hasRequiredFields()) {
                outcome = "success";
            } else {
                heartbeat = null;
                outcome = "invalid_response";
            }
        } catch (RestClientException | HttpMessageConversionException exception) {
            outcome = classify(exception);
        }

        return new Sample(heartbeat, outcome);
    }

    private static String classify(NestedRuntimeException exception) {
        if (exception.contains(SocketTimeoutException.class)) {
            return "timeout";
        }
        return switch (exception) {
            case RestClientResponseException ignored -> "http_error";
            case ResourceAccessException ignored -> "connection_error";
            case UnknownContentTypeException ignored -> "invalid_response";
            default -> exception.contains(HttpMessageConversionException.class)
                    ? "invalid_response" : "client_error";
        };
    }

    // Version and revision are optional while older worker pods finish rolling out.
    record Heartbeat(String instance, String zone, Instant observedAt, String version, String configRevision) {
        boolean hasRequiredFields() {
            return StringUtils.hasText(instance) && StringUtils.hasText(zone) && observedAt != null;
        }
    }

    private record Sample(Heartbeat heartbeat, String outcome) {}

    record Result(Heartbeat heartbeat, long elapsedMs, String outcome, CircuitBreaker.State circuitState, String track) {}
}

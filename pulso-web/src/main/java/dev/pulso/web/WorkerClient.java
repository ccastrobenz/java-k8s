package dev.pulso.web;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;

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
    private final RestClient client;
    private final Meter.MeterProvider<Timer> requests;

    WorkerClient(RestClient client, MeterRegistry registry) {
        this.client = client;
        this.requests = Timer.builder("pulso.worker.request")
                .description("Time spent querying the worker")
                .withRegistry(registry);
    }

    Result check() {
        long startedAt = System.nanoTime();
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

        Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);
        requests.withTags("outcome", outcome).record(elapsed);
        return new Result(heartbeat, elapsed.toMillis());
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

    record Heartbeat(String instance, String zone, Instant observedAt) {
        boolean hasRequiredFields() {
            return StringUtils.hasText(instance) && StringUtils.hasText(zone) && observedAt != null;
        }
    }

    record Result(Heartbeat heartbeat, long elapsedMs) {}
}

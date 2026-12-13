package dev.pulso.web;

import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@RestController
class PulseController {
    private static final Logger logger = LoggerFactory.getLogger(PulseController.class);

    private final RestClient worker;
    private final String instance;

    PulseController(@Value("${pulso.worker-url}") String workerUrl,
                    @Value("${pulso.instance}") String instance) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(700));
        requestFactory.setReadTimeout(Duration.ofSeconds(1));
        this.worker = RestClient.builder()
                .baseUrl(workerUrl)
                .requestFactory(requestFactory)
                .build();
        this.instance = instance;
    }

    @GetMapping("/api/pulse")
    ResponseEntity<Pulse> pulse() {
        long startedAt = System.nanoTime();
        Heartbeat heartbeat = fetchHeartbeat();
        long elapsedMs = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();

        var pulse = new Pulse(
                heartbeat == null ? "DEGRADED" : "UP",
                instance, heartbeat, elapsedMs, Instant.now());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pulse);
    }

    private Heartbeat fetchHeartbeat() {
        try {
            return worker.get()
                    .uri("/api/heartbeat")
                    // A new connection lets the Kubernetes Service select a backend for each sample.
                    .header(HttpHeaders.CONNECTION, "close")
                    .retrieve()
                    .body(Heartbeat.class);
        } catch (RestClientException exception) {
            logger.debug("No se pudo consultar pulso-worker", exception);
            return null;
        }
    }

    record Heartbeat(String instance, String zone, Instant observedAt) {}
    record Pulse(String status, String webInstance, Heartbeat worker, long elapsedMs, Instant checkedAt) {}
}

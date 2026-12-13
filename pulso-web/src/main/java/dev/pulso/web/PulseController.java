package dev.pulso.web;

import java.time.Instant;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PulseController {
    private final WorkerClient worker;
    private final String instance;

    PulseController(WorkerClient worker, @Value("${pulso.instance}") String instance) {
        this.worker = worker;
        this.instance = instance;
    }

    @GetMapping("/api/pulse")
    ResponseEntity<Pulse> pulse() {
        WorkerClient.Result result = worker.check();
        Status status = result.heartbeat() == null ? Status.DEGRADED : Status.UP;
        var pulse = new Pulse(status, instance, result.heartbeat(), result.elapsedMs(), Instant.now(),
                result.outcome(), result.circuitState());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pulse);
    }

    enum Status {
        UP, DEGRADED
    }

    record Pulse(Status status, String webInstance, WorkerClient.Heartbeat worker, long elapsedMs, Instant checkedAt,
                 String outcome, CircuitBreaker.State circuitState) {}
}

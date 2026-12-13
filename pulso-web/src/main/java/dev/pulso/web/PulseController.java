package dev.pulso.web;

import java.time.Instant;
import java.util.Optional;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PulseController {
    private final WorkerRouter worker;
    private final String instance;
    private final Optional<Tracer> tracer;

    PulseController(WorkerRouter worker, @Value("${pulso.instance}") String instance, Optional<Tracer> tracer) {
        this.worker = worker;
        this.instance = instance;
        this.tracer = tracer;
    }

    @GetMapping("/api/pulse")
    ResponseEntity<Pulse> pulse() {
        WorkerClient.Result result = worker.check();
        Status status = result.heartbeat() == null ? Status.DEGRADED : Status.UP;
        String traceId = tracer.map(Tracer::currentSpan).map(Span::context)
                .filter(context -> Boolean.TRUE.equals(context.sampled()))
                .map(TraceContext::traceId)
                .orElse(null);
        var pulse = new Pulse(status, instance, result.heartbeat(), result.elapsedMs(), Instant.now(),
                result.outcome(), result.circuitState(), result.track(), traceId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pulse);
    }

    enum Status {
        UP, DEGRADED
    }

    record Pulse(Status status, String webInstance, WorkerClient.Heartbeat worker, long elapsedMs, Instant checkedAt,
                 String outcome, CircuitBreaker.State circuitState, String track, String traceId) {}
}

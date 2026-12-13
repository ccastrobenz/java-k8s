package dev.pulso.worker;

import java.time.Instant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class WorkerController {
    private final String instance;
    private final String zone;

    WorkerController(@Value("${pulso.instance}") String instance,
                     @Value("${pulso.zone}") String zone) {
        this.instance = instance;
        this.zone = zone;
    }

    @GetMapping("/api/heartbeat")
    Heartbeat heartbeat() {
        return new Heartbeat(instance, zone, Instant.now());
    }

    record Heartbeat(String instance, String zone, Instant observedAt) {}
}

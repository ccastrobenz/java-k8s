package dev.pulso.worker;

import java.time.Instant;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class WorkerController {
    private final String instance;
    private final String version;
    private final WorkerSettings settings;
    private final boolean demo;
    private final Semaphore cpuSlots = new Semaphore(2);

    WorkerController(@Value("${pulso.instance}") String instance,
                     @Value("${pulso.version}") String version,
                     WorkerSettings settings, Environment environment) {
        this.instance = instance;
        this.version = version;
        this.settings = settings;
        this.demo = environment.acceptsProfiles(Profiles.of("demo"));
    }

    @GetMapping("/api/heartbeat")
    Heartbeat heartbeat() {
        WorkerSettings.Snapshot config = settings.snapshot();
        if (demo) {
            simulate(config);
        }
        return new Heartbeat(instance, config.zone(), Instant.now(), version, config.revision());
    }

    private void simulate(WorkerSettings.Snapshot config) {
        if (config.unavailable()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (config.cpuMs() > 0 && cpuSlots.tryAcquire()) {
            try {
                long startedAt = System.nanoTime();
                long duration = TimeUnit.MILLISECONDS.toNanos(config.cpuMs());
                while (System.nanoTime() - startedAt < duration) {
                    Thread.onSpinWait();
                }
            } finally {
                cpuSlots.release();
            }
        }
        if (config.delayMs() > 0) {
            try {
                Thread.sleep(config.delayMs());
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
        }
    }

    record Heartbeat(String instance, String zone, Instant observedAt, String version, String configRevision) {}
}

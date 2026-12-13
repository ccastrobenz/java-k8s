package dev.pulso.worker;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

@Component
@RefreshScope
class WorkerSettings {
    private final Snapshot current;

    WorkerSettings(@Value("${pulso.zone}") String zone,
                   @Value("${pulso.config-revision}") String revision,
                   @Value("${pulso.demo-delay-ms}") long delayMs,
                   @Value("${pulso.demo-unavailable}") boolean unavailable,
                   @Value("${pulso.demo-cpu-ms}") long cpuMs) {
        Assert.hasText(zone, "pulso.zone must not be blank");
        Assert.hasText(revision, "pulso.config-revision must not be blank");
        Assert.isTrue(delayMs >= 0 && delayMs <= 10000, "pulso.demo-delay-ms must be between 0 and 10000");
        Assert.isTrue(cpuMs >= 0 && cpuMs <= 80, "pulso.demo-cpu-ms must be between 0 and 80");
        this.current = new Snapshot(zone, revision, delayMs, unavailable, cpuMs);
    }

    public Snapshot snapshot() {
        return current;
    }

    record Snapshot(String zone, String revision, long delayMs, boolean unavailable, long cpuMs) {}
}

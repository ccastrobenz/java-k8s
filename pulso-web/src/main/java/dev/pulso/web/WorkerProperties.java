package dev.pulso.web;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.Assert;

@ConfigurationProperties("pulso")
record WorkerProperties(URI workerUrl, Duration workerConnectTimeout, Duration workerReadTimeout,
                        int workerMaxConcurrentCalls) {
    private static final Duration MIN_TIMEOUT = Duration.ofMillis(1);
    private static final Duration MAX_TIMEOUT = Duration.ofMillis(Integer.MAX_VALUE);

    WorkerProperties {
        validateBaseUrl(workerUrl, "pulso.worker-url");
        validateTimeout(workerConnectTimeout, "pulso.worker-connect-timeout");
        validateTimeout(workerReadTimeout, "pulso.worker-read-timeout");
        Assert.isTrue(workerMaxConcurrentCalls > 0, "pulso.worker-max-concurrent-calls must be positive");
    }

    static void validateBaseUrl(URI workerUrl, String property) {
        Assert.isTrue(workerUrl != null && workerUrl.getHost() != null
                        && ("http".equalsIgnoreCase(workerUrl.getScheme())
                            || "https".equalsIgnoreCase(workerUrl.getScheme()))
                        && workerUrl.getPort() != 0 && workerUrl.getPort() <= 65535
                        && workerUrl.getRawQuery() == null && workerUrl.getRawFragment() == null,
                () -> property + " must be an absolute HTTP or HTTPS base URL");
    }

    private static void validateTimeout(Duration timeout, String property) {
        Assert.isTrue(timeout != null && timeout.compareTo(MIN_TIMEOUT) >= 0
                        && timeout.compareTo(MAX_TIMEOUT) <= 0,
                () -> property + " must be between 1ms and " + MAX_TIMEOUT.toMillis() + "ms");
    }
}

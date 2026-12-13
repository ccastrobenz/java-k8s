package dev.pulso.web;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class WorkerClientTest {

    @Test
    void skipsAtCapacityAndReleasesTheSlotAfterTheWorkerResponds() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var meters = new SimpleMeterRegistry();
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            RestClient.Builder builder = RestClient.builder().baseUrl("http://stable");
            var server = MockRestServiceServer.bindTo(builder).build();
            var heartbeat = withSuccess("""
                    {"instance":"stable","zone":"Demo","observedAt":"2026-12-12T12:00:00Z"}
                    """, MediaType.APPLICATION_JSON);
            server.expect(times(2), requestTo("http://stable/api/heartbeat")).andRespond(request -> {
                started.countDown();
                try {
                    if (!release.await(5, SECONDS)) {
                        throw new IOException("Timed out waiting to release the simulated worker");
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IOException(exception);
                }
                return heartbeat.createResponse(request);
            });

            var client = new WorkerClient(builder.build(), meters, "stable", 1);
            var first = executor.submit(client::check);
            var inflight = meters.get("pulso.worker.inflight").tag("track", "stable").gauge();
            try {
                assertThat(started.await(5, SECONDS)).isTrue();
                assertThat(inflight.value()).isEqualTo(1);
                for (int attempt = 0; attempt < 3; attempt++) {
                    WorkerClient.Result skipped = client.check();
                    assertThat(skipped.outcome()).isEqualTo("saturated");
                    assertThat(skipped.circuitState().name()).isEqualTo("CLOSED");
                }
            } finally {
                release.countDown();
            }

            assertThat(first.get(5, SECONDS).outcome()).isEqualTo("success");
            assertThat(client.check().outcome()).isEqualTo("success");
            assertThat(inflight.value()).isZero();
            assertThat(meters.get("pulso.worker.request").tag("track", "stable")
                    .tag("outcome", "saturated").timer().count()).isEqualTo(3);
            server.verify();
        }
    }
}

package dev.pulso.web;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class WorkerRouterTest {

    @Test
    void routesEveryFifthCallToCanaryAndKeepsFailuresOnThatTrack() {
        try (var meters = new SimpleMeterRegistry()) {
            RestClient.Builder stable = RestClient.builder().baseUrl("http://stable");
            RestClient.Builder canary = RestClient.builder().baseUrl("http://canary");
            var stableServer = MockRestServiceServer.bindTo(stable).build();
            var canaryServer = MockRestServiceServer.bindTo(canary).build();
            stableServer.expect(times(5), requestTo("http://stable/api/heartbeat"))
                    .andRespond(withSuccess("""
                            {"instance":"stable","zone":"Demo","observedAt":"2026-12-12T12:00:00Z"}
                            """, MediaType.APPLICATION_JSON));
            canaryServer.expect(requestTo("http://canary/api/heartbeat"))
                    .andRespond(withServiceUnavailable());

            var router = new WorkerRouter(
                    new WorkerClient(stable.build(), meters, "stable", 8),
                    new WorkerClient(canary.build(), meters, "canary", 8));
            for (int call = 1; call <= 4; call++) {
                assertThat(router.check().track()).isEqualTo("stable");
            }
            WorkerClient.Result canaryResult = router.check();
            assertThat(canaryResult.track()).isEqualTo("canary");
            assertThat(canaryResult.outcome()).isEqualTo("http_error");
            assertThat(router.check().outcome()).isEqualTo("success");
            assertThat(meters.get("pulso.worker.request").tag("track", "canary")
                    .tag("outcome", "http_error").timer().count()).isEqualTo(1L);
            stableServer.verify();
            canaryServer.verify();
        }
    }
}

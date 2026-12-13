package dev.pulso.web;

import java.net.SocketTimeoutException;
import java.util.Optional;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PulseControllerTest {
    private static final String WORKER_URL = "http://pulso-worker:8081";
    private static final String HEARTBEAT = """
            {"instance":"worker-1","zone":"Demo","observedAt":"2026-12-12T12:00:00Z","version":"v1","configRevision":"r1"}
            """;

    private SimpleMeterRegistry meters;
    private MockRestServiceServer workerServer;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        meters = new SimpleMeterRegistry();
        RestClient.Builder builder = RestClient.builder().baseUrl(WORKER_URL);
        workerServer = MockRestServiceServer.bindTo(builder).build();
        var stable = new WorkerClient(builder.build(), meters, "stable", 8);
        var router = new WorkerRouter(stable, null);
        mvc = MockMvcBuilders.standaloneSetup(new PulseController(router, "web-1", Optional.empty()))
                .build();
    }

    @AfterEach
    void tearDown() {
        meters.close();
    }

    @Test
    void reportsWorkerOnSuccess() throws Exception {
        expectHeartbeat(withSuccess(HEARTBEAT, MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/pulse"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.webInstance").value("web-1"))
                .andExpect(jsonPath("$.worker.instance").value("worker-1"))
                .andExpect(jsonPath("$.worker.zone").value("Demo"))
                .andExpect(jsonPath("$.worker.version").value("v1"))
                .andExpect(jsonPath("$.worker.configRevision").value("r1"))
                .andExpect(jsonPath("$.elapsedMs").isNumber());

        workerServer.verify();
        assertRequestCount("success", 1);
    }

    @Test
    void staysAvailableWhenWorkerTimesOut() throws Exception {
        expectHeartbeat(withException(new SocketTimeoutException("Read timed out")));

        mvc.perform(get("/api/pulse"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"))
                .andExpect(jsonPath("$.worker").doesNotExist());

        workerServer.verify();
        assertRequestCount("timeout", 1);
    }

    @Test
    void reportsRecoveryOnTheNextSuccessfulHeartbeat() throws Exception {
        expectHeartbeat(withServiceUnavailable());
        expectHeartbeat(withSuccess(HEARTBEAT, MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/pulse"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"));
        mvc.perform(get("/api/pulse"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.worker.instance").value("worker-1"));

        workerServer.verify();
        assertRequestCount("http_error", 1);
        assertRequestCount("success", 1);
    }

    @Test
    void rejectsMalformedOrIncompleteHeartbeats() throws Exception {
        expectHeartbeat(withSuccess("{", MediaType.APPLICATION_JSON));
        expectHeartbeat(withSuccess("{}", MediaType.APPLICATION_JSON));

        mvc.perform(get("/api/pulse"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"));
        mvc.perform(get("/api/pulse"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"));

        workerServer.verify();
        assertRequestCount("invalid_response", 2);
    }

    @Test
    void skipsWorkerCallsAfterThreeConsecutiveFailures() throws Exception {
        expectHeartbeat(withServiceUnavailable());
        expectHeartbeat(withServiceUnavailable());
        expectHeartbeat(withServiceUnavailable());

        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(get("/api/pulse"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.circuitState").value("CLOSED"));
        }
        mvc.perform(get("/api/pulse"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.circuitState").value("OPEN"))
                .andExpect(jsonPath("$.outcome").value("http_error"));
        mvc.perform(get("/api/pulse"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEGRADED"))
                .andExpect(jsonPath("$.outcome").value("circuit_open"));

        workerServer.verify();
        assertRequestCount("http_error", 3);
        assertRequestCount("circuit_open", 1);
        assertThat(meters.get("pulso.worker.circuit.transitions")
                .tags("track", "stable", "from", "CLOSED", "to", "OPEN").counter().count()).isEqualTo(1);
    }

    private void expectHeartbeat(ResponseCreator response) {
        workerServer.expect(requestTo(WORKER_URL + "/api/heartbeat")).andRespond(response);
    }

    private void assertRequestCount(String outcome, long count) {
        assertThat(meters.get("pulso.worker.request").tag("outcome", outcome).timer().count()).isEqualTo(count);
    }
}

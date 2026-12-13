package dev.pulso.web;

import java.net.URI;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@SpringBootApplication
@EnableConfigurationProperties(WorkerProperties.class)
public class PulsoWebApplication {
    public static void main(String[] args) {
        SpringApplication.run(PulsoWebApplication.class, args);
    }

    @Bean
    WorkerRouter workerRouter(RestClient.Builder builder, WorkerProperties properties, MeterRegistry registry,
                              @Value("${PULSO_CANARY_URL:}") String canaryUrl) {
        WorkerClient stable = workerClient(builder, properties.workerUrl(), properties, registry, "stable");
        WorkerClient canary = null;
        if (!canaryUrl.isBlank()) {
            URI canaryUri = URI.create(canaryUrl);
            WorkerProperties.validateBaseUrl(canaryUri, "PULSO_CANARY_URL");
            canary = workerClient(builder, canaryUri, properties, registry, "canary");
        }
        return new WorkerRouter(stable, canary);
    }

    private WorkerClient workerClient(RestClient.Builder builder, URI url, WorkerProperties properties,
                                      MeterRegistry registry, String track) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.workerConnectTimeout());
        requestFactory.setReadTimeout(properties.workerReadTimeout());
        RestClient client = builder.clone().baseUrl(url.toString())
                .requestFactory(requestFactory)
                .build();
        return new WorkerClient(client, registry, track, properties.workerMaxConcurrentCalls());
    }
}

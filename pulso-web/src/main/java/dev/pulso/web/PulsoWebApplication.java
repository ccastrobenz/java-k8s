package dev.pulso.web;

import io.micrometer.core.instrument.MeterRegistry;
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
    WorkerClient workerClient(RestClient.Builder builder, WorkerProperties properties, MeterRegistry registry) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.workerConnectTimeout());
        requestFactory.setReadTimeout(properties.workerReadTimeout());
        RestClient client = builder.baseUrl(properties.workerUrl().toString())
                .requestFactory(requestFactory)
                .build();
        return new WorkerClient(client, registry);
    }
}

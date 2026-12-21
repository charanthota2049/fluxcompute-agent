package com.fluxcompute.agent.config;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class BackendClientConfig {
    @Bean
    public RestClient backendRestClient(@Value("${fluxcompute.server.base-url}") String baseUrl,
                                       AgentProperties properties) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10)).build());
        factory.setReadTimeout(Duration.ofSeconds(30));
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory)
                .defaultHeaders(headers -> {
                    if (!properties.getToken().isBlank()) headers.setBearerAuth(properties.getToken());
                }).build();
    }
}

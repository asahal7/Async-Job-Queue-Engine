package com.abdimaalik.worker.extraction;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("gemini")
public record GeminiProperties(String apiKey, String model, String baseUrl, Duration timeout, int requestsPerMinute) {

    public GeminiProperties {
        apiKey = apiKey == null ? "" : apiKey.strip();
        if (requestsPerMinute < 1) {
            throw new IllegalArgumentException("gemini.requests-per-minute must be at least 1");
        }
    }

    /** Records print all their fields by default, which would put the key in logs. */
    @Override
    public String toString() {
        return "GeminiProperties[model=" + model + ", baseUrl=" + baseUrl + ", timeout=" + timeout
                + ", requestsPerMinute=" + requestsPerMinute + ", apiKey=<hidden>]";
    }
}

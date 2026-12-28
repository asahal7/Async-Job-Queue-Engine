package com.abdimaalik.worker.config;

import java.time.Clock;
import java.time.Duration;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.abdimaalik.worker.extraction.GeminiInvoiceExtractor;
import com.abdimaalik.worker.extraction.GeminiProperties;
import com.abdimaalik.worker.extraction.InvoiceExtractor;
import com.abdimaalik.worker.extraction.StubInvoiceExtractor;
import com.abdimaalik.worker.validation.InvoiceValidator;
import com.fasterxml.jackson.databind.ObjectMapper;

@Configuration
@EnableConfigurationProperties(GeminiProperties.class)
public class ExtractionConfig {

    @Bean
    @ConditionalOnProperty(name = "extractor.provider", havingValue = "gemini")
    InvoiceExtractor geminiExtractor(GeminiProperties properties, ObjectMapper json) {
        return new GeminiInvoiceExtractor(properties, json);
    }

    @Bean
    @ConditionalOnProperty(name = "extractor.provider", havingValue = "stub")
    InvoiceExtractor stubExtractor(@Value("${extractor.stub.delay}") Duration delay) {
        LoggerFactory.getLogger(ExtractionConfig.class).warn("Using the STUB extractor: results are not real");
        return new StubInvoiceExtractor(delay);
    }

    @Bean
    InvoiceValidator invoiceValidator() {
        return new InvoiceValidator(Clock.systemUTC());
    }
}

package com.abdimaalik.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.abdimaalik.worker.domain.Job;
import com.abdimaalik.worker.domain.JobStatus;
import com.abdimaalik.worker.dto.JobMessage;
import com.abdimaalik.worker.repository.JobRepository;
import com.abdimaalik.worker.service.JobProcessingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** What ends up in the database for good and bad model output. */
@SpringBootTest
@Import(FakeExtractor.Config.class)
class ExtractionResultIntegrationTest extends ContainersBase {

    @Autowired FakeExtractor extractor;
    @Autowired JobRepository jobs;
    @Autowired JobProcessingService service;
    @Autowired ObjectMapper json;

    private final UUID id = UUID.randomUUID();
    private final String text = TestInvoices.textFor(id);

    @Test
    void goodOutputIsStoredAsACompletedInvoice() throws Exception {
        Job job = process(TestInvoices.valid());

        assertThat(job.getStatus()).isEqualTo(JobStatus.COMPLETED);
        assertThat(job.getReviewReasons()).isNull();
        JsonNode result = json.readTree(job.getResult());
        assertThat(result.path("total").isTextual()).as("money is stored as a string").isTrue();
        assertThat(result.path("total").asText()).isEqualTo("30.60");
        assertThat(result.path("date").asText()).isEqualTo("2025-03-14");
        assertThat(result.path("lineItems")).hasSize(2);
    }

    @Test
    void sumsThatDoNotAddUpNeedReviewWithReasons() throws Exception {
        Job job = process(TestInvoices.valid().replace("\"30.60\"", "\"99.99\""));

        assertThat(job.getStatus()).isEqualTo(JobStatus.NEEDS_REVIEW);
        assertThat(json.readTree(job.getReviewReasons()).get(0).asText())
                .isEqualTo("subtotal + tax is 30.60 but total is 99.99");
        assertThat(json.readTree(job.getResult()).path("supplier").asText()).isEqualTo("Larkmoor Test Supplies Ltd");
    }

    /** Bad output must end as NEEDS_REVIEW after one call. In particular, NUL must not cause a database error. */
    @ParameterizedTest
    @ValueSource(strings = {"", "I cannot do that", "{\"supplier\": \"cut o", "[1,2]",
            "{\"supplier\": \"a\\u0000b\"}", "raw nul \u0000 char", "{\"supplier\": \"\\ud800\"}"})
    void unusableOutputNeedsReviewAndIsNotRetried(String output) {
        Job job = process(output);

        assertThat(job.getStatus()).isEqualTo(JobStatus.NEEDS_REVIEW);
        assertThat(job.getReviewReasons()).isNotBlank();
        assertThat(job.getAttempts()).isEqualTo(1);
        assertThat(extractor.callCount(text)).isEqualTo(1);
    }

    private Job process(String modelOutput) {
        extractor.script(text, () -> modelOutput);
        jobs.save(new Job(id, "INVOICE_EXTRACTION", text, JobStatus.PENDING, Instant.now()));
        service.process(new JobMessage(id), false);
        return jobs.findById(id).orElseThrow();
    }
}

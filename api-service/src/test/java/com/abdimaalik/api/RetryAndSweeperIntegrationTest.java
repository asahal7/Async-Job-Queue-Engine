package com.abdimaalik.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.abdimaalik.api.outbox.StaleJobSweeper;

@SpringBootTest
@AutoConfigureMockMvc
class RetryAndSweeperIntegrationTest extends ContainersBase {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired StaleJobSweeper sweeper;

    private final UUID id = UUID.randomUUID();

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM outbox");
        jdbc.update("DELETE FROM jobs");
    }

    @Test
    void failedJobShowsItsErrorAndCanBeRetried() throws Exception {
        insert("FAILED", 4, 0);
        mvc.perform(get("/jobs/{id}", id))
                .andExpect(jsonPath("$.attempts").value(4))
                .andExpect(jsonPath("$.lastError").value("HTTP 503"));

        mvc.perform(post("/jobs/{id}/retry", id))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"));

        mvc.perform(get("/jobs/{id}", id)).andExpect(jsonPath("$.attempts").value(0));
        assertThat(outboxRows()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "PROCESSING", "COMPLETED", "NEEDS_REVIEW"})
    void onlyFailedJobsCanBeRetried(String status) throws Exception {
        insert(status, 1, 0);
        mvc.perform(post("/jobs/{id}/retry", id)).andExpect(status().isConflict());
        assertThat(outboxRows()).isZero();
    }

    @Test
    void resultAndReviewReasonsAreReturned() throws Exception {
        insert("NEEDS_REVIEW", 1, 0);
        jdbc.update("""
                UPDATE jobs SET review_reasons = '["total is missing"]', result = '{"supplier": "Stub Ltd",
                    "lineItems": [{"description": "a", "amount": "1.10"}], "subtotal": "1.10", "total": null}'""");
        mvc.perform(get("/jobs/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("NEEDS_REVIEW"))
                .andExpect(jsonPath("$.reviewReasons[0]").value("total is missing"))
                .andExpect(jsonPath("$.result.supplier").value("Stub Ltd"))
                .andExpect(jsonPath("$.result.lineItems[0].amount").value("1.10"));
    }

    @Test
    void retryingAnUnknownJobIs404() throws Exception {
        mvc.perform(post("/jobs/{id}/retry", id)).andExpect(status().isNotFound());
    }

    @Test
    void concurrentRetriesQueueTheJobOnce() throws Exception {
        insert("FAILED", 4, 0);
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            results.add(pool.submit(() -> {
                gate.await();
                return mvc.perform(post("/jobs/{id}/retry", id)).andReturn().getResponse().getStatus();
            }));
        }
        gate.countDown();
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> r : results) {
            codes.add(r.get());
        }
        pool.shutdown();
        assertThat(codes).containsOnly(202, 409);
        assertThat(codes).filteredOn(c -> c == 202).hasSize(1);
        assertThat(outboxRows()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "PROCESSING"})
    void staleJobGetsANewMessageOnce(String status) {
        insert(status, 2, 3600);
        assertThat(sweeper.requeueStaleJobs()).isEqualTo(1);
        assertThat(sweeper.requeueStaleJobs()).as("second sweep").isZero();
        assertThat(outboxRows()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status || attempts || claim_token FROM jobs", String.class))
                .as("back to PENDING, attempts kept, old owner fenced off").isEqualTo("PENDING21");
    }

    @Test
    void freshAndFinishedJobsAreLeftAlone() {
        insert("PROCESSING", 1, 60);
        assertThat(sweeper.requeueStaleJobs()).isZero();
        jdbc.update("UPDATE jobs SET status = 'FAILED', updated_at = now() - interval '1 day'");
        assertThat(sweeper.requeueStaleJobs()).isZero();
    }

    private void insert(String status, int attempts, int ageSeconds) {
        jdbc.update("""
                INSERT INTO jobs (id, type, input_text, status, attempts, last_error, created_at, updated_at)
                VALUES (?, 'INVOICE_EXTRACTION', 'x', ?, ?, 'HTTP 503', now(), now() - make_interval(secs => ?))""",
                id, status, attempts, ageSeconds);
    }

    private int outboxRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox WHERE job_id = ?", Integer.class, id);
    }
}

package com.abdimaalik.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.abdimaalik.api.dto.SubmitJobRequest;
import com.fasterxml.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class JobApiIntegrationTest extends ContainersBase {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    // ---- submit and fetch ------------------------------------------------------------------

    @Test
    void submitReturns202AndJobCanBeFetched() throws Exception {
        String id = submit("Invoice 1", null).jobId();

        mvc.perform(get("/jobs/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobId").value(id))
                .andExpect(jsonPath("$.type").value("INVOICE_EXTRACTION"))
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void textAtTheSizeLimitIsAccepted() throws Exception {
        mvc.perform(submitRequest("x".repeat(SubmitJobRequest.MAX_TEXT_CHARS))).andExpect(status().isAccepted());
    }

    // ---- 400 / 404 / 413 -------------------------------------------------------------------

    @Test
    void unknownJobIs404() throws Exception {
        mvc.perform(get("/jobs/{id}", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.title").value("Job not found"));
    }

    @Test
    void malformedJobIdIs400() throws Exception {
        mvc.perform(get("/jobs/not-a-uuid")).andExpect(status().isBadRequest());
    }

    @Test
    void missingFieldsAreReportedByName() throws Exception {
        mvc.perform(post("/jobs").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[?(@.field=='type')]").exists())
                .andExpect(jsonPath("$.errors[?(@.field=='text')]").exists());
    }

    @Test
    void unknownTypeIs400AndListsAllowedValues() throws Exception {
        mvc.perform(post("/jobs").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"SEND_EMAIL\",\"text\":\"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("INVOICE_EXTRACTION")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "not json",
            "{\"type\":\"INVOICE_EXTRACTION\"}",
            "{\"type\":\"INVOICE_EXTRACTION\",\"text\":\"\"}",
            "{\"type\":\"INVOICE_EXTRACTION\",\"text\":\"  \\n\\t \"}",
            "{\"type\":\"INVOICE_EXTRACTION\",\"text\":\"a\\u0000b\"}",
            "{\"type\":\"INVOICE_EXTRACTION\",\"text\":123}",
            "{\"type\":0,\"text\":\"x\"}"
    })
    void invalidBodiesAre400(String body) throws Exception {
        mvc.perform(post("/jobs").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void textOverTheSizeLimitIs400() throws Exception {
        mvc.perform(submitRequest("x".repeat(SubmitJobRequest.MAX_TEXT_CHARS + 1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("text"));
    }

    @Test
    void hugeBodyIs413() throws Exception {
        mvc.perform(submitRequest("x".repeat(300 * 1024))).andExpect(status().isPayloadTooLarge());
    }

    // ---- Idempotency-Key -------------------------------------------------------------------

    @Test
    void sameKeyAndBodyReturnsTheSameJob() throws Exception {
        String key = UUID.randomUUID().toString();
        String first = submit("Invoice A", key).jobId();

        MvcResult second = mvc.perform(submitRequest("Invoice A").header("Idempotency-Key", key))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn();

        assertThat(body(second).get("jobId")).isEqualTo(first);
        assertThat(jobsWithKey(key)).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentBodyIs422() throws Exception {
        String key = UUID.randomUUID().toString();
        submit("Invoice A", key);

        mvc.perform(submitRequest("Invoice B").header("Idempotency-Key", key))
                .andExpect(status().isUnprocessableEntity());
        assertThat(jobsWithKey(key)).isEqualTo(1);
    }

    @Test
    void withoutAKeyEverySubmitIsANewJob() throws Exception {
        assertThat(submit("same", null).jobId()).isNotEqualTo(submit("same", null).jobId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"   ", "caf\u00e9"})
    void invalidKeyIs400(String key) throws Exception {
        mvc.perform(submitRequest("x").header("Idempotency-Key", key)).andExpect(status().isBadRequest());
    }

    @Test
    void concurrentRetriesWithOneKeyCreateExactlyOneJob() throws Exception {
        String key = UUID.randomUUID().toString();
        int callers = 20;
        CountDownLatch gate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        List<Future<Submitted>> futures = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            futures.add(pool.submit(() -> {
                gate.await();
                return submit("Invoice race", key);
            }));
        }
        gate.countDown();

        Set<String> ids = new HashSet<>();
        int created = 0;
        for (Future<Submitted> f : futures) {
            Submitted s = f.get();
            ids.add(s.jobId());
            created += s.replayed() ? 0 : 1;
        }
        pool.shutdown();

        assertThat(ids).hasSize(1);
        assertThat(created).as("responses that were not replays").isEqualTo(1);
        assertThat(jobsWithKey(key)).isEqualTo(1);
    }

    // ---- helpers ---------------------------------------------------------------------------

    private record Submitted(String jobId, boolean replayed) {
    }

    private Submitted submit(String text, String key) throws Exception {
        MockHttpServletRequestBuilder request = submitRequest(text);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        MvcResult result = mvc.perform(request).andExpect(status().isAccepted()).andReturn();
        return new Submitted((String) body(result).get("jobId"),
                "true".equals(result.getResponse().getHeader("Idempotent-Replayed")));
    }

    private MockHttpServletRequestBuilder submitRequest(String text) throws Exception {
        return post("/jobs").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("type", "INVOICE_EXTRACTION", "text", text)));
    }

    private Map<?, ?> body(MvcResult result) throws Exception {
        return json.readValue(result.getResponse().getContentAsString(), Map.class);
    }

    private int jobsWithKey(String key) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM jobs WHERE idempotency_key = ?", Integer.class, key);
    }
}

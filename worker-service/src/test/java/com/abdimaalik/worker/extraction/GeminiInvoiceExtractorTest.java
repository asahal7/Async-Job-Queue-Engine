package com.abdimaalik.worker.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/** Runs the real client against a local HTTP server that plays Gemini. */
class GeminiInvoiceExtractorTest {

    private static final String KEY = "fake-key-for-tests";

    private final ObjectMapper json = new ObjectMapper();
    private HttpServer server;
    private volatile int status = 200;
    private volatile String body = "";
    private volatile String retryAfterHeader;
    private volatile long delayMs;
    private volatile String receivedKey;
    private volatile String receivedUri;
    private volatile String receivedBody;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", exchange -> {
            receivedKey = exchange.getRequestHeaders().getFirst("x-goog-api-key");
            receivedUri = exchange.getRequestURI().toString();
            receivedBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (retryAfterHeader != null) {
                exchange.getResponseHeaders().add("Retry-After", retryAfterHeader);
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            // Headers go out at once; only the body is slow. The timeout has to cover that too.
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void returnsTheModelTextWithoutItsThoughts() throws Exception {
        body = """
                {"candidates": [{"finishReason": "STOP", "content": {"parts": [
                  {"thought": true, "text": "hmm"}, {"text": "{\\"a\\":"}, {"text": "1}"}]}}]}""";
        assertThat(extractor().extract("INVOICE")).isEqualTo("{\"a\":1}");
    }

    @Test
    void sendsTheKeyOnlyInAHeaderAndTheInvoiceOnlyAsUserContent() throws Exception {
        body = "{\"candidates\": []}";
        extractor().extract("INVOICE TEXT");

        assertThat(receivedKey).isEqualTo(KEY);
        assertThat(receivedUri).isEqualTo("/v1beta/models/test-model:generateContent").doesNotContain(KEY);
        assertThat(receivedBody).doesNotContain(KEY);
        JsonNode request = json.readTree(receivedBody);
        assertThat(request.at("/contents/0/parts/0/text").asText()).isEqualTo("INVOICE TEXT");
        assertThat(request.at("/systemInstruction/parts/0/text").asText()).doesNotContain("INVOICE TEXT");
        assertThat(request.at("/generationConfig/responseMimeType").asText()).isEqualTo("application/json");
        assertThat(request.at("/generationConfig/responseSchema/required")).hasSize(8);
    }

    @Test
    void blockedAnswerGivesEmptyTextForTheValidatorToReject() throws Exception {
        body = "{\"promptFeedback\": {\"blockReason\": \"SAFETY\"}}";
        assertThat(extractor().extract("x")).isEmpty();
    }

    @Test
    void rateLimitIsTemporaryAndCarriesTheRequestedWait() {
        status = 429;
        body = """
                {"error": {"status": "RESOURCE_EXHAUSTED", "message": "Quota exceeded", "details": [
                  {"@type": "type.googleapis.com/google.rpc.Help"},
                  {"@type": "type.googleapis.com/google.rpc.RetryInfo", "retryDelay": "36.4s"}]}}""";
        TransientExtractionException e = transientFailure();
        assertThat(e.retryAfter()).isEqualTo(Duration.ofSeconds(37));
        assertThat(e).hasMessageContaining("429").hasMessageContaining("Quota exceeded");
    }

    @Test
    void retryAfterHeaderIsUsedWhenTheBodyHasNoDelay() {
        status = 429;
        retryAfterHeader = "12";
        assertThat(transientFailure().retryAfter()).isEqualTo(Duration.ofSeconds(12));
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 500, 502, 503, 504})
    void serverErrorsAreTemporary(int code) {
        status = code;
        assertThat(transientFailure().retryAfter()).isZero();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404})
    void clientErrorsArePermanent(int code) {
        status = code;
        assertThatThrownBy(() -> extractor().extract("x")).isInstanceOf(PermanentExtractionException.class);
    }

    @Test
    void slowResponseBodyTimesOut() {
        body = "{\"candidates\": []}";
        delayMs = 5_000;
        long start = System.nanoTime();
        assertThat(transientFailure()).hasMessageContaining("did not answer within 1000 ms");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void unreachableServerIsTemporary() {
        server.stop(0);
        assertThat(transientFailure()).hasMessageContaining("Could not reach Gemini");
    }

    @Test
    void unreadableResponseIsTemporary() {
        body = "<html>proxy error</html>";
        assertThat(transientFailure()).hasMessageContaining("unreadable");
    }

    @Test
    void theKeyNeverShowsUpInErrorsOrLogs() {
        status = 400;
        body = "{\"error\": {\"message\": \"Bad key " + KEY + "\"}}";
        assertThatThrownBy(() -> extractor().extract("x")).hasMessageNotContaining(KEY).hasMessageContaining("<hidden>");
        assertThat(properties(6000).toString()).doesNotContain(KEY);
    }

    @Test
    void missingKeyFailsAtStartup() {
        GeminiProperties noKey = new GeminiProperties(" ", "m", "http://localhost", Duration.ofSeconds(1), 10);
        assertThatThrownBy(() -> new GeminiInvoiceExtractor(noKey, json)).hasMessageContaining("GEMINI_API_KEY");
    }

    @Test
    void requestsAreSpacedToStayUnderTheLimit() throws Exception {
        body = "{\"candidates\": []}";
        GeminiInvoiceExtractor extractor = new GeminiInvoiceExtractor(properties(300), json); // one per 200 ms
        long start = System.nanoTime();
        for (int i = 0; i < 4; i++) {
            extractor.extract("x");
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(600));
    }

    private TransientExtractionException transientFailure() {
        return catchThrowableOfType(() -> extractor().extract("x"), TransientExtractionException.class);
    }

    private GeminiInvoiceExtractor extractor() {
        return new GeminiInvoiceExtractor(properties(6000), json);
    }

    private GeminiProperties properties(int requestsPerMinute) {
        return new GeminiProperties(KEY, "test-model", "http://127.0.0.1:" + server.getAddress().getPort(),
                Duration.ofSeconds(1), requestsPerMinute);
    }
}

package com.abdimaalik.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Runs the real jars as separate processes, the way they run in production, and takes parts away while
 * jobs are in progress. Build api-service and worker-service first (mvn package).
 */
@Testcontainers(disabledWithoutDocker = true)
class SystemTest {

    /** Matches the invoice StubInvoiceExtractor returns, so validation accepts it. */
    private static final String INVOICE = "Stub Supplies Ltd, invoice STUB-1, total 24.00 GBP";
    private static final Duration STUB_DELAY = Duration.ofSeconds(4);

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final Network NETWORK = Network.newNetwork();

    private static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:16-alpine")
            .withNetwork(NETWORK).withNetworkAliases("postgres")
            .withEnv(Map.of("POSTGRES_DB", "jobs", "POSTGRES_USER", "app", "POSTGRES_PASSWORD", "test-only"))
            .waitingFor(Wait.forSuccessfulCommand("pg_isready -h 127.0.0.1 -U app -d jobs"));
    private static final GenericContainer<?> RABBIT = new GenericContainer<>("rabbitmq:3-management")
            .withNetwork(NETWORK).withNetworkAliases("rabbitmq")
            .withCreateContainerCmdModifier(c -> c.withHostName("rabbitmq")) // node name must survive a restart
            .withEnv(Map.of("RABBITMQ_DEFAULT_USER", "app", "RABBITMQ_DEFAULT_PASS", "test-only"))
            .waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));
    private static final GenericContainer<?> API = service("api-service")
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/actuator/health").withStartupTimeout(Duration.ofMinutes(2)));

    private static GenericContainer<?> worker;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        RABBIT.start();
        API.start();
        worker = startWorker();
    }

    @AfterAll
    static void stop() {
        for (GenericContainer<?> c : List.of(worker, API, RABBIT, POSTGRES)) {
            c.stop();
        }
        NETWORK.close();
    }

    @Test
    void submittedInvoiceComesBackAsStructuredData() throws Exception {
        JsonNode job = awaitFinished(submit());
        assertThat(job.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(job.at("/result/total").asText()).isEqualTo("24.00");
        assertThat(job.at("/result/lineItems/0/description").asText()).isEqualTo("Sample item");
    }

    /** SIGKILL: no shutdown hooks, no graceful anything. */
    @Test
    void jobSurvivesItsWorkerBeingKilled() throws Exception {
        String id = submit();
        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> status(id).equals("PROCESSING"));

        worker.getDockerClient().killContainerCmd(worker.getContainerId()).exec();
        assertThat(status(id)).as("nobody is working on it now").isEqualTo("PROCESSING");
        worker.stop();
        worker = startWorker();

        JsonNode job = awaitFinished(id);
        assertThat(job.path("status").asText()).isEqualTo("COMPLETED");
        assertThat(job.path("attempts").asInt()).as("the killed attempt counts").isEqualTo(2);
    }

    @Test
    void jobsSubmittedWhileRabbitIsStoppedAreProcessedLater() throws Exception {
        docker(RABBIT, false);
        List<String> ids = submit(5);
        docker(RABBIT, true);
        assertAllCompleted(ids);
    }

    @Test
    void jobsSurviveADatabaseRestart() throws Exception {
        List<String> ids = submit(5);
        await().until(() -> status(ids.get(0)).equals("PROCESSING"));
        docker(POSTGRES, false);
        Thread.sleep(STUB_DELAY.toMillis() + 2_000); // the worker finishes a job and cannot save the result
        docker(POSTGRES, true);
        assertAllCompleted(ids);
    }

    // ---- helpers ---------------------------------------------------------------------------

    private static GenericContainer<?> startWorker() {
        GenericContainer<?> container = service("worker-service")
                .withEnv("EXTRACTOR_PROVIDER", "stub")
                .withEnv("EXTRACTOR_STUB_DELAY", STUB_DELAY.toMillis() + "ms")
                .waitingFor(Wait.forLogMessage(".*Started WorkerServiceApplication.*", 1)
                        .withStartupTimeout(Duration.ofMinutes(2)));
        container.start();
        return container;
    }

    private static GenericContainer<?> service(String module) {
        Path jar = Path.of("..", module, "target", module + "-0.0.1-SNAPSHOT.jar");
        if (!Files.exists(jar)) {
            throw new IllegalStateException("Build " + module + " first: cd " + module + " && mvn package");
        }
        ImageFromDockerfile image = new ImageFromDockerfile()
                .withFileFromPath("app.jar", jar)
                .withDockerfileFromBuilder(b -> b.from("eclipse-temurin:21-jre-jammy")
                        .copy("app.jar", "/app.jar")
                        .entryPoint("java", "-Xmx256m", "-XX:+UseSerialGC", "-jar", "/app.jar").build());
        return new GenericContainer<>(image).withNetwork(NETWORK)
                .withEnv(Map.of("DB_URL", "jdbc:postgresql://postgres:5432/jobs", "DB_USERNAME", "app",
                        "DB_PASSWORD", "test-only", "RABBITMQ_HOST", "rabbitmq",
                        "RABBITMQ_USERNAME", "app", "RABBITMQ_PASSWORD", "test-only"));
    }

    /** Stops or starts the same container, so its data and network alias stay. */
    private static void docker(GenericContainer<?> container, boolean start) {
        if (start) {
            container.getDockerClient().startContainerCmd(container.getContainerId()).exec();
        } else {
            container.getDockerClient().stopContainerCmd(container.getContainerId()).withTimeout(10).exec();
        }
    }

    private static List<String> submit(int count) throws Exception {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(submit());
        }
        return ids;
    }

    private static String submit() throws Exception {
        String body = JSON.writeValueAsString(Map.of("type", "INVOICE_EXTRACTION", "text", INVOICE));
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(uri("/jobs"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(202);
        return JSON.readTree(response.body()).path("jobId").asText();
    }

    private static JsonNode job(String id) throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(uri("/jobs/" + id)).build(),
                HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(response.body());
    }

    /** Empty while the API cannot reach the database. */
    private static String status(String id) throws Exception {
        JsonNode status = job(id).path("status");
        return status.isTextual() ? status.asText() : "";
    }

    private static JsonNode awaitFinished(String id) throws Exception {
        await().atMost(Duration.ofMinutes(3)).pollInterval(Duration.ofMillis(250))
                .until(() -> List.of("COMPLETED", "NEEDS_REVIEW", "FAILED").contains(status(id)));
        return job(id);
    }

    private static void assertAllCompleted(List<String> ids) throws Exception {
        for (String id : ids) {
            assertThat(awaitFinished(id).path("status").asText()).isEqualTo("COMPLETED");
        }
    }

    private static URI uri(String path) {
        return URI.create("http://" + API.getHost() + ":" + API.getMappedPort(8080) + path);
    }
}

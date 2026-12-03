package org.pokubuy.notifications;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0")
@ActiveProfiles("mock")
@EnabledIfEnvironmentVariable(named = "NOTIFICATIONS_TEST_DATABASE_URL", matches = ".+")
class NotificationFlowTest {
    private static final String BOUNCE_TOKEN = "local-development-bounce-token-only";
    private static final TestSmtpServer SMTP = new TestSmtpServer();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;
    @LocalManagementPort
    int managementPort;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("NOTIFICATIONS_TEST_DATABASE_URL"));
        properties.add("spring.datasource.username",
                () -> System.getenv().getOrDefault("NOTIFICATIONS_TEST_DATABASE_USER", "postgres"));
        properties.add("spring.datasource.password",
                () -> System.getenv().getOrDefault("NOTIFICATIONS_TEST_DATABASE_PASSWORD", ""));
        properties.add("spring.mail.host", () -> "127.0.0.1");
        properties.add("spring.mail.port", SMTP::port);
    }

    @AfterAll
    static void stopClients() throws IOException {
        HTTP.close();
        SMTP.close();
    }

    @Test
    void retriesTemporaryRejectionsAndProcessesAuthenticatedBounce() throws Exception {
        UUID id = UUID.randomUUID();
        Map<String, String> event = event(id, "retry@example.test");
        assertThat(submit(event).path("queued").asBoolean()).isTrue();
        assertThat(submit(event).path("queued").asBoolean()).isFalse();
        assertState(id, "SMTP_ACCEPTED", 3, null);
        assertThat(jdbc.queryForObject("SELECT payload IS NULL FROM email_notification WHERE event_id = ?",
                Boolean.class, id)).isTrue();

        Map<String, Object> bounce = Map.of("messageId", "<" + id + "@pokubuy.test>", "smtpCode", 550);
        assertThat(post("/internal/smtp/bounces", bounce, "wrong").statusCode()).isEqualTo(401);
        assertThat(post("/internal/smtp/bounces", bounce, BOUNCE_TOKEN).statusCode()).isEqualTo(204);
        assertThat(post("/internal/smtp/bounces", bounce, BOUNCE_TOKEN).statusCode()).isEqualTo(204);
        assertState(id, "BOUNCED", 3, 550);
    }

    @Test
    void stopsOnPermanentRejection() throws Exception {
        UUID id = UUID.randomUUID();
        submit(event(id, "reject@example.test"));
        assertState(id, "BOUNCED", 1, 550);
    }

    @Test
    void stopsAfterFiveRetries() throws Exception {
        UUID id = UUID.randomUUID();
        submit(event(id, "exhaust@example.test"));
        assertState(id, "FAILED", 6, 451);
    }

    @Test
    void acceptsAccountCreatedWithoutConfirmationLink() throws Exception {
        UUID id = UUID.randomUUID();
        assertThat(submit(Map.of(
                "eventId", id.toString(),
                "type", "ACCOUNT_CREATED",
                "recipient", "new-account@example.test"
        )).path("queued").asBoolean()).isTrue();
        assertState(id, "SMTP_ACCEPTED", 1, null);
        var scrape = HTTP.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + managementPort + "/actuator/prometheus")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body()).contains(
                "notifications_queue_messages{state=\"QUEUED\"}",
                "notifications_queue_oldest_pending_seconds",
                "notifications_events_total{result=\"enqueued\"}",
                "notifications_smtp_retries_total",
                "notifications_smtp_failed_total",
                "notifications_smtp_bounces_total",
                "notifications_smtp_acceptance_seconds_count{type=\"ACCOUNT_CREATED\"}",
                "le=\"60.0\"",
                "le=\"300.0\""
        );
    }

    @Test
    void rejectsExternalConfirmationLink() throws Exception {
        var response = post("/mock/events", Map.of("eventId", UUID.randomUUID(), "type", "ACCOUNT_REGISTERED",
                "recipient", "buyer@example.test", "actionUrl", "https://example.test/verify"), null);
        assertThat(response.statusCode()).isEqualTo(400);
    }

    private JsonNode submit(Map<String, String> event) throws Exception {
        var response = post("/mock/events", event, null);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
        return json.readTree(response.body());
    }

    private void assertState(UUID id, String state, int attempts, Integer code) {
        await().atMost(Duration.ofSeconds(45)).untilAsserted(() -> {
            var response = HTTP.send(HttpRequest.newBuilder(uri("/mock/events/" + id)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            JsonNode status = json.readTree(response.body());
            assertThat(status.path("state").asText()).isEqualTo(state);
            assertThat(status.path("attempts").asInt()).isEqualTo(attempts);
            if (code != null) {
                assertThat(status.path("smtpCode").asInt()).isEqualTo(code);
            }
        });
    }

    private HttpResponse<String> post(String path, Object payload, String token) throws Exception {
        var request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static Map<String, String> event(UUID id, String recipient) {
        return Map.of("eventId", id.toString(), "type", "ORDER_PAID", "recipient", recipient, "reference", "PB-42");
    }
}

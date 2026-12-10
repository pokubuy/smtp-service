package org.pokubuy.notifications;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.subethamail.smtp.server.SMTPServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "management.server.port=0")
@ActiveProfiles({"mock", "backend-relay"})
@EnabledIfEnvironmentVariable(named = "NOTIFICATIONS_TEST_DATABASE_URL", matches = ".+")
class NotificationFlowTest {
    private static final String BOUNCE_TOKEN = "local-development-bounce-token-only";
    private static final String RELAY_PASSWORD = "integration-test-relay";
    private static final String RELAY_FROM = "notifications@pokubuy.test";
    private static final String RELAY_SOURCE = "integration-test-backend";
    private static final String OUTBOX_HEADER = "X-Pokubuy-Notification-Id";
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
    @Autowired
    SMTPServer relay;
    @Autowired
    MeterRegistry metrics;

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("NOTIFICATIONS_TEST_DATABASE_URL"));
        properties.add("spring.datasource.username",
                () -> System.getenv().getOrDefault("NOTIFICATIONS_TEST_DATABASE_USER", "postgres"));
        properties.add("spring.datasource.password",
                () -> System.getenv().getOrDefault("NOTIFICATIONS_TEST_DATABASE_PASSWORD", ""));
        properties.add("spring.mail.host", () -> "127.0.0.1");
        properties.add("spring.mail.port", SMTP::port);
        properties.add("SMTP_RELAY_PORT", () -> 0);
        properties.add("SMTP_RELAY_PASSWORD", () -> RELAY_PASSWORD);
        properties.add("SMTP_RELAY_FROM", () -> RELAY_FROM);
        properties.add("SMTP_RELAY_SOURCE", () -> RELAY_SOURCE);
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

    @Test
    void deliversBackendMailAndDeduplicatesRepeatedSmtpSubmission() throws Exception {
        long outboxId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        UUID id = relayEventId(outboxId);
        var client = relayClient();
        client.setUsername("backend");
        client.setPassword(RELAY_PASSWORD);
        client.getJavaMailProperties().setProperty("mail.smtp.auth", "true");
        var duplicateCounter = metrics.counter("notifications.events", "result", "duplicate");
        double duplicatesBefore = duplicateCounter.count();

        client.send(backendMessage(client, outboxId, "Новое обращение в поддержку"));
        assertState(id, "SMTP_ACCEPTED", 1, null);
        client.send(backendMessage(client, outboxId, "Повтор того же уведомления"));

        assertThat(duplicateCounter.count()).isEqualTo(duplicatesBefore + 1);
        assertState(id, "SMTP_ACCEPTED", 1, null);
        var delivered = findOutboundMail(id);
        assertThat(delivered.getHeader(OUTBOX_HEADER, null)).isEqualTo(Long.toString(outboxId));
        assertThat(delivered.getSubject()).isEqualTo("Новое обращение в поддержку");
        assertThat(delivered.getContent().toString().strip()).isEqualTo("Тестовый текст письма");
        assertThat(delivered.getAllRecipients()).extracting(Object::toString).containsExactly("relay@example.test");
    }

    @Test
    void rejectsBackendMailWithoutSmtpAuthentication() throws Exception {
        long outboxId = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        var client = relayClient();
        var message = backendMessage(client, outboxId, "Письмо без аутентификации");

        assertThatThrownBy(() -> client.send(message))
                .isInstanceOf(MailSendException.class)
                .hasMessageContaining("530");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_notification WHERE event_id = ?",
                Integer.class, relayEventId(outboxId))).isZero();
    }

    private JavaMailSenderImpl relayClient() {
        var client = new JavaMailSenderImpl();
        client.setHost("127.0.0.1");
        client.setPort(relay.getPortAllocated());
        client.getJavaMailProperties().setProperty("mail.smtp.connectiontimeout", "5000");
        client.getJavaMailProperties().setProperty("mail.smtp.timeout", "5000");
        return client;
    }

    private static MimeMessage backendMessage(JavaMailSenderImpl client, long outboxId, String subject) throws Exception {
        var message = client.createMimeMessage();
        var mime = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
        mime.setFrom(RELAY_FROM);
        mime.setTo("relay@example.test");
        mime.setSubject(subject);
        mime.setText("Тестовый текст письма");
        message.setHeader(OUTBOX_HEADER, Long.toString(outboxId));
        return message;
    }

    private static UUID relayEventId(long outboxId) {
        return UUID.nameUUIDFromBytes((RELAY_SOURCE + ":" + outboxId).getBytes(StandardCharsets.UTF_8));
    }

    private static MimeMessage findOutboundMail(UUID id) throws Exception {
        var session = Session.getInstance(new Properties());
        for (String raw; (raw = SMTP.nextMessage()) != null; ) {
            var message = new MimeMessage(session, new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8)));
            if (("<" + id + "@pokubuy.test>").equals(message.getMessageID())) {
                return message;
            }
        }
        throw new AssertionError("Missing outbound mail for " + id);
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

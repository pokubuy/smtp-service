package org.pokubuy.notifications;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@EnabledIfEnvironmentVariable(named = "NOTIFICATIONS_TEST_GATEWAY_URL", matches = ".+")
class GatewaySmtpIntegrationTest {
    private static final String SUBJECT = "Новое обращение в поддержку";
    private static final String RECIPIENT = "support@pokubuy.test";
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void deliversSupportTicketEmailThroughGatewayAndSmtpRelay() throws Exception {
        URI gateway = URI.create(System.getenv("NOTIFICATIONS_TEST_GATEWAY_URL"));
        URI mailpit = URI.create(System.getenv().getOrDefault("NOTIFICATIONS_TEST_MAILPIT_URL", "http://127.0.0.1:8025"));
        String username = "smtpcheck" + UUID.randomUUID().toString().substring(0, 8);

        try (var http = HttpClient.newHttpClient()) {
            var registration = send(http, request(gateway.resolve("/users/clients"))
                    .POST(jsonBody(Map.of("username", username, "email", username + "@example.test",
                            "password", "SmtpDemo-42!"))), 200);
            String token = json.readTree(registration).path("accessToken").asText();
            assertThat(token.isBlank()).as("Gateway issued an access token").isFalse();
            var ticket = send(http, request(gateway.resolve("/support/tickets"))
                    .header("Authorization", "Bearer " + token)
                    .POST(jsonBody(Map.of("subject", "SMTP integration", "message", "Notify support"))), 201);
            UUID ticketId = UUID.fromString(json.readTree(ticket).path("id").asText());

            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                var delivered = findTicketMail(http, mailpit, ticketId);
                assertThat(delivered).as("Mailpit messages for ticket %s", ticketId).hasSize(1);
                var raw = send(http, request(mailpit.resolve("/api/v1/message/" + delivered.getFirst() + "/raw")).GET(), 200);
                var message = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(raw));
                String outboxId = message.getHeader("X-Pokubuy-Notification-Id", null);
                assertThat(outboxId).matches("[1-9][0-9]*");
                String source = System.getenv().getOrDefault("SMTP_RELAY_SOURCE", "pokubuy-backend");
                UUID relayId = UUID.nameUUIDFromBytes((source + ":" + outboxId).getBytes(StandardCharsets.UTF_8));

                assertThat(message.getMessageID()).startsWith("<" + relayId + "@");
                assertThat(message.getSubject()).isEqualTo(SUBJECT);
                assertThat(message.getContent().toString()).contains(ticketId.toString());
                assertThat(message.getAllRecipients()).extracting(Object::toString).containsExactly(RECIPIENT);
            });
        }
    }

    private List<String> findTicketMail(HttpClient http, URI mailpit, UUID ticketId) throws Exception {
        var inbox = send(http, request(mailpit.resolve("/api/v1/messages")).GET(), 200);
        List<String> ids = new ArrayList<>();
        for (JsonNode summary : json.readTree(inbox).path("messages")) {
            if (SUBJECT.equals(summary.path("Subject").asText())
                    && summary.path("Snippet").asText().contains(ticketId.toString())) {
                ids.add(summary.path("ID").asText());
            }
        }
        return ids;
    }

    private HttpRequest.BodyPublisher jsonBody(Map<String, String> payload) {
        return HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload));
    }

    private static HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json");
    }

    private static byte[] send(HttpClient http, HttpRequest.Builder builder, int status) throws Exception {
        var request = builder.build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).as("%s %s", request.method(), request.uri()).isEqualTo(status);
        return response.body();
    }
}

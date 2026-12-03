package org.pokubuy.notifications;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SmtpDeliveryTest {
    @Test
    void sendsUtf8EmailAndPreservesMessageId() throws Exception {
        try (var server = new TestSmtpServer()) {
            SmtpDelivery smtp = smtp(server);
            NotificationEvent event = new NotificationEvent(UUID.randomUUID(), NotificationType.ACCOUNT_REGISTERED,
                    "buyer@example.test", null, null, "https://account.pokubuy.test/verify?t=test-token", null);

            assertThat(smtp.send(event).outcome()).isEqualTo(SmtpDelivery.Outcome.ACCEPTED);
            String raw = server.nextMessage();
            assertThat(raw).isNotNull();
            var message = new MimeMessage(Session.getInstance(new Properties()),
                    new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8)));
            assertThat(message.getSubject()).isEqualTo("Подтвердите аккаунт");
            assertThat(message.getContent().toString()).contains(event.actionUrl());
            assertThat(smtp.eventId(message.getMessageID())).isEqualTo(event.eventId());
        }
    }

    @Test
    void distinguishesRetryableAndPermanentSmtpReplies() throws Exception {
        try (var server = new TestSmtpServer()) {
            SmtpDelivery smtp = smtp(server);
            UUID id = UUID.randomUUID();
            var temporary = new NotificationEvent(id, NotificationType.ORDER_PAID,
                    "retry@example.test", "42", null, null, null);
            var permanent = new NotificationEvent(id, NotificationType.ORDER_PAID,
                    "reject@example.test", "42", null, null, null);

            assertThat(smtp.send(temporary)).isEqualTo(new SmtpDelivery.Result(SmtpDelivery.Outcome.RETRY, 451));
            assertThat(smtp.send(permanent)).isEqualTo(new SmtpDelivery.Result(SmtpDelivery.Outcome.PERMANENT_REJECTION, 550));
        }
    }

    private static SmtpDelivery smtp(TestSmtpServer server) {
        var sender = new JavaMailSenderImpl();
        sender.setHost("127.0.0.1");
        sender.setPort(server.port());
        sender.getJavaMailProperties().setProperty("mail.smtp.timeout", "5000");
        return new SmtpDelivery(sender, new NotificationSettings("no-reply@pokubuy.test",
                "account.pokubuy.test", "", ""));
    }
}

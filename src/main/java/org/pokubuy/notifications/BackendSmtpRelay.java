package org.pokubuy.notifications;

import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.subethamail.smtp.MessageHandler;
import org.subethamail.smtp.RejectException;
import org.subethamail.smtp.auth.EasyAuthenticationHandlerFactory;
import org.subethamail.smtp.auth.LoginFailedException;
import org.subethamail.smtp.server.SMTPServer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Properties;
import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@Profile("backend-relay")
class BackendSmtpRelay {
    private static final Logger log = LoggerFactory.getLogger(BackendSmtpRelay.class);
    private static final int MAX_BYTES = 64 * 1024;
    private static final String NOTIFICATION_ID = "X-Pokubuy-Notification-Id";
    private static final Session MIME = Session.getInstance(new Properties());

    @Bean(initMethod = "start", destroyMethod = "stop")
    SMTPServer backendSmtpServer(
            EventIntake intake,
            @Value("${SMTP_RELAY_PORT:2525}") int port,
            @Value("${SMTP_RELAY_PASSWORD}") String password,
            @Value("${SMTP_RELAY_FROM:notifications@pokubuy.test}") String from,
            @Value("${SMTP_RELAY_SOURCE:pokubuy-backend}") String source
    ) {
        if (password.isBlank() || from.isBlank() || source.isBlank()) {
            throw new IllegalArgumentException("SMTP relay settings must not be blank");
        }
        byte[] expected = password.getBytes(StandardCharsets.UTF_8);
        var authentication = new EasyAuthenticationHandlerFactory((user, supplied, context) -> {
            if (!"backend".equals(user) || !MessageDigest.isEqual(expected, supplied.getBytes(StandardCharsets.UTF_8))) {
                throw new LoginFailedException();
            }
        });
        return SMTPServer.port(port)
                .hostName("smtp-service")
                .authenticationHandlerFactory(authentication)
                .requireAuth()
                .showAuthCapabilitiesBeforeSTARTTLS(true)
                .maxConnections(20)
                .maxRecipients(1)
                .maxMessageSize(MAX_BYTES)
                .connectionTimeoutMs(10000)
                .messageHandlerFactory(context -> new RelayMessage(intake, from, source))
                .build();
    }

    private static final class RelayMessage implements MessageHandler {
        private final EventIntake intake;
        private final String sender;
        private final String source;
        private String recipient;

        private RelayMessage(EventIntake intake, String sender, String source) {
            this.intake = intake;
            this.sender = sender;
            this.source = source;
        }

        @Override
        public void from(String address) throws RejectException {
            if (!sender.equalsIgnoreCase(address)) {
                throw new RejectException(550, "Sender is not allowed");
            }
        }

        @Override
        public void recipient(String address) {
            recipient = address;
        }

        @Override
        public String data(InputStream data) throws RejectException, IOException {
            byte[] raw = data.readNBytes(MAX_BYTES + 1);
            if (raw.length > MAX_BYTES) {
                throw new RejectException(552, "Message exceeds size limit");
            }
            try {
                var message = new MimeMessage(MIME, new ByteArrayInputStream(raw));
                long id = Long.parseLong(message.getHeader(NOTIFICATION_ID, null));
                String subject = message.getSubject();
                if (id <= 0 || subject == null || subject.isBlank() || subject.length() > 512
                        || subject.indexOf('\r') >= 0 || subject.indexOf('\n') >= 0
                        || !message.isMimeType("text/plain") || !(message.getContent() instanceof String body)) {
                    throw new RejectException(554, "Invalid backend notification");
                }
                UUID eventId = UUID.nameUUIDFromBytes((source + ":" + id).getBytes(StandardCharsets.UTF_8));
                intake.acceptBackendMail(eventId, recipient, new NotificationEvent.RelayedMail(id, subject, body));
                return "Notification queued";
            } catch (MessagingException | IllegalArgumentException invalid) {
                throw new RejectException(554, "Invalid backend notification");
            } catch (RuntimeException failure) {
                log.warn("Cannot enqueue backend notification ({})", failure.getClass().getSimpleName());
                throw new RejectException(451, "Notification queue unavailable");
            }
        }

        @Override
        public void done() {}
    }
}

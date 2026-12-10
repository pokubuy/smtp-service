package org.pokubuy.notifications;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;

@Component
final class SmtpDelivery {
    private final JavaMailSender sender;
    private final String from;
    private final String messageIdDomain;

    SmtpDelivery(JavaMailSender sender, NotificationSettings settings) {
        this.sender = sender;
        this.from = settings.from();
        this.messageIdDomain = from.substring(from.lastIndexOf('@') + 1);
    }

    Result send(NotificationEvent event) {
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper mime = new MimeMessageHelper(message, StandardCharsets.UTF_8.name());
            mime.setValidateAddresses(true);
            mime.setFrom(from);
            mime.setTo(event.recipient());
            if (event.relayedMail() == null) {
                mime.setSubject(event.type().subject);
                mime.setText(body(event));
            } else {
                var mail = event.relayedMail();
                mime.setSubject(mail.subject());
                mime.setText(mail.body());
                message.setHeader("X-Pokubuy-Notification-Id", Long.toString(mail.notificationId()));
            }
            message.setHeader("Message-ID", "<" + event.eventId() + "@" + messageIdDomain + ">");
            sender.send(message);
            return new Result(Outcome.ACCEPTED, null);
        } catch (MessagingException invalidMessage) {
            return new Result(Outcome.INVALID_MESSAGE, null);
        } catch (MailException failure) {
            Integer code = smtpCode(failure, Collections.newSetFromMap(new IdentityHashMap<>()));
            Outcome outcome = code != null && code >= 500 && code < 600
                    ? Outcome.PERMANENT_REJECTION : Outcome.RETRY;
            return new Result(outcome, code);
        }
    }

    UUID eventId(String messageId) {
        String suffix = "@" + messageIdDomain + ">";
        if (!messageId.startsWith("<") || !messageId.endsWith(suffix)
                || messageId.length() != 37 + suffix.length()) {
            throw new IllegalArgumentException("Invalid Message-ID");
        }
        return UUID.fromString(messageId.substring(1, 37));
    }

    private static String body(NotificationEvent event) {
        StringBuilder text = new StringBuilder(event.type().description);
        append(text, "Номер", event.reference());
        append(text, "Статус", event.status());
        append(text, "Детали", event.details());
        if (event.type().hasAccountLink()) {
            text.append("\n\n").append(event.actionUrl());
        }
        return text.append("\n\nКоманда Pokubuy\n").toString();
    }

    private static void append(StringBuilder text, String label, String value) {
        if (value != null && !value.isBlank()) {
            text.append("\n").append(label).append(" — ").append(value);
        }
    }

    private static Integer smtpCode(Throwable failure, Set<Throwable> seen) {
        if (failure == null || !seen.add(failure)) {
            return null;
        }
        if (failure instanceof SMTPAddressFailedException rejected) {
            return rejected.getReturnCode();
        }
        if (failure instanceof MessagingException messaging) {
            Integer recipientCode = smtpCode(messaging.getNextException(), seen);
            if (recipientCode != null) {
                return recipientCode;
            }
        }
        if (failure instanceof SMTPSendFailedException rejected) {
            return rejected.getReturnCode();
        }
        if (failure instanceof MailSendException send) {
            for (Exception failedMessage : send.getMessageExceptions()) {
                Integer code = smtpCode(failedMessage, seen);
                if (code != null) {
                    return code;
                }
            }
        }
        return smtpCode(failure.getCause(), seen);
    }

    enum Outcome { ACCEPTED, RETRY, PERMANENT_REJECTION, INVALID_MESSAGE }

    record Result(Outcome outcome, Integer smtpCode) {}
}

package org.pokubuy.notifications;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
final class EventIntake {
    private final NotificationSettings settings;
    private final Validator validator;
    private final PayloadCipher cipher;
    private final EmailQueue queue;
    private final Counter enqueued;
    private final Counter duplicates;

    EventIntake(NotificationSettings settings, Validator validator, PayloadCipher cipher, EmailQueue queue,
                MeterRegistry metrics) {
        this.settings = settings;
        this.validator = validator;
        this.cipher = cipher;
        this.queue = queue;
        this.enqueued = metrics.counter("notifications.events", "result", "enqueued");
        this.duplicates = metrics.counter("notifications.events", "result", "duplicate");
    }

    boolean accept(NotificationEvent event) {
        if (event == null || event.type() == NotificationType.BACKEND_MAIL || event.relayedMail() != null) {
            throw new IllegalArgumentException("Invalid notification event");
        }
        validateFields(event);
        event.validateContent(settings.accountHost());
        return enqueue(event);
    }

    void acceptBackendMail(UUID id, String recipient, NotificationEvent.RelayedMail mail) {
        var event = new NotificationEvent(id, NotificationType.BACKEND_MAIL, recipient, null, null, null, null, mail);
        validateFields(event);
        enqueue(event);
    }

    private void validateFields(NotificationEvent event) {
        if (!validator.validate(event).isEmpty()) {
            throw new IllegalArgumentException("Invalid notification event fields");
        }
    }

    private boolean enqueue(NotificationEvent event) {
        boolean queued = queue.enqueue(event.eventId(), cipher.encrypt(event));
        (queued ? enqueued : duplicates).increment();
        return queued;
    }
}

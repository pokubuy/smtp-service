package org.pokubuy.notifications;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Validator;
import org.springframework.stereotype.Service;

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
        if (event == null || !validator.validate(event).isEmpty()) {
            throw new IllegalArgumentException("Invalid notification event fields");
        }
        event.validateContent(settings.accountHost());
        boolean queued = queue.enqueue(event.eventId(), cipher.encrypt(event));
        (queued ? enqueued : duplicates).increment();
        return queued;
    }
}

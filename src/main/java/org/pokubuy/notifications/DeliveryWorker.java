package org.pokubuy.notifications;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.pokubuy.notifications.EmailQueue.State.*;

@Component
final class DeliveryWorker {
    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);
    private static final int BATCH_SIZE = 20;

    private final EmailQueue queue;
    private final PayloadCipher cipher;
    private final SmtpDelivery smtp;
    private final MeterRegistry metrics;
    private final Counter retries;
    private final Counter failed;

    DeliveryWorker(EmailQueue queue, PayloadCipher cipher, SmtpDelivery smtp, MeterRegistry metrics) {
        this.queue = queue;
        this.cipher = cipher;
        this.smtp = smtp;
        this.metrics = metrics;
        this.retries = metrics.counter("notifications.smtp.retries");
        this.failed = metrics.counter("notifications.smtp.failed");
        for (SmtpDelivery.Outcome outcome : SmtpDelivery.Outcome.values()) {
            metrics.counter("notifications.smtp.attempts", "outcome", outcome.name());
        }
        metrics.counter("notifications.smtp.attempts", "outcome", "expired");
        for (NotificationType type : NotificationType.values()) {
            metrics.timer("notifications.smtp.acceptance", "type", type.name());
        }
    }

    @Scheduled(fixedDelayString = "${notifications.poll-interval-ms:250}")
    void deliverQueued() {
        int expired = queue.expireLastAttempts();
        if (expired > 0) {
            failed.increment(expired);
            metrics.counter("notifications.smtp.attempts", "outcome", "expired").increment(expired);
            log.warn("SMTP queue expired {} final attempts", expired);
        }
        for (int processed = 0; processed < BATCH_SIZE; processed++) {
            Optional<EmailQueue.Job> job = queue.claim();
            if (job.isEmpty()) {
                break;
            }
            deliver(job.get());
        }
    }

    private void deliver(EmailQueue.Job job) {
        NotificationEvent event;
        try {
            event = cipher.decrypt(job.id(), job.payload());
        } catch (RuntimeException invalidPayload) {
            // Leave the lease intact so another worker can retry after a configuration fix.
            log.error("Cannot read queued notification {}", job.id());
            return;
        }
        SmtpDelivery.Result result = smtp.send(event);
        metrics.counter("notifications.smtp.attempts", "outcome", result.outcome().name()).increment();
        switch (result.outcome()) {
            case ACCEPTED -> {
                if (queue.finish(job, SMTP_ACCEPTED, null)) {
                    Duration elapsed = Duration.between(job.createdAt().toInstant(), Instant.now());
                    metrics.timer("notifications.smtp.acceptance", "type", event.type().name())
                            .record(elapsed.isNegative() ? Duration.ZERO : elapsed);
                }
            }
            case PERMANENT_REJECTION -> queue.finish(job, BOUNCED, result.smtpCode());
            case INVALID_MESSAGE -> fail(job, null);
            case RETRY -> {
                if (job.attempt() < EmailQueue.MAX_ATTEMPTS) {
                    if (queue.retry(job, 1 << (job.attempt() - 1), result.smtpCode())) {
                        retries.increment();
                    }
                } else {
                    fail(job, result.smtpCode());
                }
            }
        }
    }

    private void fail(EmailQueue.Job job, Integer smtpCode) {
        if (queue.finish(job, FAILED, smtpCode)) {
            failed.increment();
        }
    }
}

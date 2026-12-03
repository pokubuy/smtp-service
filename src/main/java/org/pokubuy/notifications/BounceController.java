package org.pokubuy.notifications;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@RestController
@RequestMapping("/internal/smtp/bounces")
class BounceController {
    private final byte[] authorization;
    private final SmtpDelivery smtp;
    private final EmailQueue queue;
    private final Counter bounces;

    BounceController(NotificationSettings settings, SmtpDelivery smtp, EmailQueue queue, MeterRegistry metrics) {
        this.authorization = ("Bearer " + settings.bounceToken()).getBytes(StandardCharsets.UTF_8);
        this.smtp = smtp;
        this.queue = queue;
        this.bounces = metrics.counter("notifications.smtp.bounces");
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void receive(@RequestHeader(value = HttpHeaders.AUTHORIZATION, defaultValue = "") String presented,
                 @Valid @RequestBody Bounce bounce) {
        if (!MessageDigest.isEqual(authorization, presented.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        UUID id;
        try {
            id = smtp.eventId(bounce.messageId());
        } catch (IllegalArgumentException malformed) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Message-ID");
        }
        if (queue.bounce(id, bounce.smtpCode())) {
            bounces.increment();
        }
    }

    record Bounce(@NotBlank @Size(max = 320) String messageId, @Min(500) @Max(599) int smtpCode) {}
}

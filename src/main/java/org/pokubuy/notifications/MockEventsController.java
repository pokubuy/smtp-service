package org.pokubuy.notifications;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@Profile("mock")
@RestController
@RequestMapping("/mock/events")
class MockEventsController {
    private final EventIntake intake;
    private final EmailQueue queue;

    MockEventsController(EventIntake intake, EmailQueue queue) {
        this.intake = intake;
        this.queue = queue;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String, Object> publish(@RequestBody NotificationEvent event) {
        boolean queued = intake.accept(event);
        return Map.of("eventId", event.eventId(), "queued", queued);
    }

    @GetMapping("/{eventId}")
    ResponseEntity<EmailQueue.Status> status(@PathVariable UUID eventId) {
        return ResponseEntity.of(queue.status(eventId));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalidEvent() {
        return ResponseEntity.badRequest().body(Map.of("error", "Invalid notification event fields"));
    }
}

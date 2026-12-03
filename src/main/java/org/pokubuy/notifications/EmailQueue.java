package org.pokubuy.notifications;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

@Repository
class EmailQueue {
    static final int MAX_ATTEMPTS = 6;

    private final JdbcTemplate jdbc;

    EmailQueue(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    boolean enqueue(UUID id, byte[] payload) {
        return jdbc.update("""
                INSERT INTO email_notification (event_id, payload) VALUES (?, ?)
                ON CONFLICT (event_id) DO NOTHING
                """, id, payload) == 1;
    }

    long countActive(State state) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM email_notification
                WHERE state IN ('QUEUED', 'SENDING') AND state = ?
                """, Long.class, state.name());
    }

    double oldestPendingSeconds() {
        return jdbc.queryForObject("""
                SELECT coalesce(extract(epoch FROM now() - min(created_at)), 0)::double precision
                FROM email_notification WHERE state IN ('QUEUED', 'SENDING')
                """, Double.class);
    }

    Optional<Job> claim() {
        return jdbc.query("""
                WITH candidate AS (
                    SELECT event_id FROM email_notification
                    WHERE attempts < ? AND (
                        (state = 'QUEUED' AND next_attempt_at <= now())
                        OR (state = 'SENDING' AND lease_until <= now())
                    )
                    ORDER BY coalesce(lease_until, next_attempt_at), created_at
                    FOR UPDATE SKIP LOCKED
                    LIMIT 1
                )
                UPDATE email_notification AS email
                SET state = 'SENDING', attempts = attempts + 1, updated_at = now(),
                    lease_until = now() + interval '90 seconds'
                FROM candidate WHERE email.event_id = candidate.event_id
                RETURNING email.event_id, email.payload, email.attempts, email.created_at
                """, (row, number) -> new Job(row.getObject("event_id", UUID.class),
                row.getBytes("payload"), row.getInt("attempts"),
                row.getObject("created_at", OffsetDateTime.class)), MAX_ATTEMPTS).stream().findFirst();
    }

    int expireLastAttempts() {
        return jdbc.update("""
                UPDATE email_notification
                SET state = 'FAILED', payload = NULL, lease_until = NULL, updated_at = now()
                WHERE state = 'SENDING' AND attempts = ? AND lease_until <= now()
                """, MAX_ATTEMPTS);
    }

    boolean retry(Job job, int delaySeconds, Integer smtpCode) {
        return jdbc.update("""
                UPDATE email_notification
                SET state = 'QUEUED', lease_until = NULL, smtp_code = ?, updated_at = now(),
                    next_attempt_at = now() + make_interval(secs => ?)
                WHERE event_id = ? AND state = 'SENDING' AND attempts = ?
                """, smtpCode, delaySeconds, job.id(), job.attempt()) == 1;
    }

    boolean finish(Job job, State state, Integer smtpCode) {
        return jdbc.update("""
                UPDATE email_notification
                SET state = ?, payload = NULL, lease_until = NULL, smtp_code = ?, updated_at = now()
                WHERE event_id = ? AND state = 'SENDING' AND attempts = ?
                """, state.name(), smtpCode, job.id(), job.attempt()) == 1;
    }

    boolean bounce(UUID id, int smtpCode) {
        return jdbc.update("""
                UPDATE email_notification
                SET state = 'BOUNCED', payload = NULL, lease_until = NULL, smtp_code = ?, updated_at = now()
                WHERE event_id = ? AND attempts > 0 AND state IN ('QUEUED', 'SENDING', 'SMTP_ACCEPTED')
                """, smtpCode, id) == 1;
    }

    Optional<Status> status(UUID id) {
        return jdbc.query("""
                SELECT event_id, state, attempts, smtp_code, created_at, updated_at, next_attempt_at
                FROM email_notification WHERE event_id = ?
                """, (row, number) -> {
            State state = State.valueOf(row.getString("state"));
            return new Status(row.getObject("event_id", UUID.class), state, row.getInt("attempts"),
                    row.getObject("smtp_code", Integer.class), row.getObject("created_at", OffsetDateTime.class),
                    row.getObject("updated_at", OffsetDateTime.class),
                    state == State.QUEUED ? row.getObject("next_attempt_at", OffsetDateTime.class) : null);
        }, id).stream().findFirst();
    }

    enum State { QUEUED, SENDING, SMTP_ACCEPTED, BOUNCED, FAILED }

    record Job(UUID id, byte[] payload, int attempt, OffsetDateTime createdAt) {}

    record Status(UUID eventId, State state, int attempts, Integer smtpCode, OffsetDateTime createdAt,
                  OffsetDateTime updatedAt, OffsetDateTime nextAttemptAt) {}
}

CREATE TABLE email_notification (
    event_id UUID PRIMARY KEY,
    payload BYTEA,
    state VARCHAR(20) NOT NULL DEFAULT 'QUEUED',
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 6),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_until TIMESTAMPTZ,
    smtp_code INTEGER,
    CONSTRAINT email_state CHECK (state IN ('QUEUED', 'SENDING', 'SMTP_ACCEPTED', 'BOUNCED', 'FAILED')),
    CONSTRAINT active_payload CHECK ((payload IS NOT NULL) = (state IN ('QUEUED', 'SENDING')))
);

CREATE INDEX email_ready_idx ON email_notification (next_attempt_at, created_at)
    WHERE state = 'QUEUED';
CREATE INDEX email_leased_idx ON email_notification (lease_until)
    WHERE state = 'SENDING';

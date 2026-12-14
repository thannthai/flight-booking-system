ALTER TABLE notifications
    ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    ADD COLUMN next_attempt_at TIMESTAMPTZ,
    ADD COLUMN locked_until TIMESTAMPTZ,
    ADD COLUMN text_body TEXT,
    ADD COLUMN html_body TEXT;

ALTER TABLE notifications DROP CONSTRAINT notifications_status_check;
ALTER TABLE notifications ADD CONSTRAINT notifications_status_check
    CHECK (status IN ('PENDING', 'SENDING', 'SENT', 'FAILED'));
ALTER TABLE notifications ADD CONSTRAINT notifications_outbox_state_check CHECK (
    (status <> 'PENDING' OR (next_attempt_at IS NOT NULL AND locked_until IS NULL))
    AND (status <> 'SENDING' OR (locked_until IS NOT NULL AND next_attempt_at IS NULL))
    AND (status NOT IN ('PENDING', 'SENDING') OR
        (type = 'TICKET_ISSUED' AND text_body IS NOT NULL AND html_body IS NOT NULL))
);

CREATE UNIQUE INDEX uq_notifications_ticket_issued
    ON notifications (booking_id, type) WHERE type = 'TICKET_ISSUED';
CREATE INDEX idx_notifications_ticket_due
    ON notifications (COALESCE(locked_until, next_attempt_at), id)
    WHERE type = 'TICKET_ISSUED' AND status IN ('PENDING', 'SENDING');

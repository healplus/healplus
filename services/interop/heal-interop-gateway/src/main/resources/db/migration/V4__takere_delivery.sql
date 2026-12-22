-- Durable handoff from the Kafka inbox. Clinical data and webhook credentials stay out of the queue.
CREATE TABLE takere_delivery (
    event_id UUID PRIMARY KEY REFERENCES event_inbox(event_id),
    task_id VARCHAR(64) NOT NULL,
    task_version VARCHAR(32) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    state VARCHAR(16) NOT NULL DEFAULT 'pending'
        CHECK (state IN ('pending','delivered','suppressed','failed')),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (task_id, task_version)
);
CREATE INDEX takere_pending ON takere_delivery(next_attempt_at) WHERE state = 'pending';

-- Transactional outbox written in the same transaction as the FHIR resource (C-08).
-- Rows carry technical identifiers only; clinical content stays in the FHIR store.
CREATE TABLE IF NOT EXISTS heal_outbox (
    event_id        UUID PRIMARY KEY,
    event_type      VARCHAR(32)  NOT NULL,
    resource_type   VARCHAR(64)  NOT NULL,
    resource_id     VARCHAR(64)  NOT NULL,
    version_id      VARCHAR(32),
    correlation_id  VARCHAR(128),
    actor_role      VARCHAR(32),
    occurred_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at    TIMESTAMP WITH TIME ZONE,
    attempts        INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT heal_outbox_event_type_chk
        CHECK (event_type IN ('resource.created', 'resource.updated', 'resource.deleted'))
);

CREATE INDEX IF NOT EXISTS heal_outbox_pending_idx ON heal_outbox (next_attempt_at, occurred_at);

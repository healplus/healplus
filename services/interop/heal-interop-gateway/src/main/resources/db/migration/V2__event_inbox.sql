-- C-08: consumer-side deduplication. The relay publishes at least once; an event id is processed once.
CREATE TABLE event_inbox (
    event_id    UUID        PRIMARY KEY,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- No submitted FHIR payload, free text, destination credentials or clinical identifiers are retained.
CREATE TABLE takere_subscription (
    id              UUID PRIMARY KEY,
    binding         CHAR(64) NOT NULL,
    active_since    TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    revoked_at      TIMESTAMPTZ
);

-- A new registration after cancellation has its own id and event cut-off.
CREATE UNIQUE INDEX takere_subscription_active_idx ON takere_subscription (binding)
    WHERE revoked_at IS NULL;

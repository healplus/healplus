-- C-09: append-only audit trail of the gateway, hash-chained so gaps and edits are detectable.
-- Holds technical identifiers only: never FHIR payloads, tokens or free text.
CREATE TABLE audit_event (
    seq              BIGSERIAL PRIMARY KEY,
    event_id         UUID         NOT NULL UNIQUE,
    contract_version VARCHAR(8)   NOT NULL,
    occurred_at      TIMESTAMPTZ  NOT NULL,
    actor_type       VARCHAR(16)  NOT NULL CHECK (actor_type IN ('human', 'system')),
    actor_id         VARCHAR(180) NOT NULL,
    actor_role       VARCHAR(80)  NOT NULL,
    client_id        VARCHAR(180),
    action           VARCHAR(80)  NOT NULL CHECK (action ~ '^[a-z][a-z0-9_]{2,79}$'),
    target_type      VARCHAR(80)  NOT NULL,
    target_id        VARCHAR(180) NOT NULL,
    patient_id       VARCHAR(180),
    case_id          VARCHAR(180),
    correlation_id   VARCHAR(128) NOT NULL,
    outcome          VARCHAR(16)  NOT NULL CHECK (outcome IN ('succeeded', 'denied', 'failed')),
    metadata         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    prev_hash        CHAR(64)     NOT NULL,
    hash             CHAR(64)     NOT NULL UNIQUE
);

CREATE INDEX audit_event_correlation_idx ON audit_event (correlation_id);
CREATE INDEX audit_event_case_idx ON audit_event (case_id) WHERE case_id IS NOT NULL;
CREATE INDEX audit_event_patient_idx ON audit_event (patient_id, occurred_at) WHERE patient_id IS NOT NULL;

CREATE FUNCTION audit_event_append_only() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'audit_event is append-only';
END;
$$;

CREATE TRIGGER audit_event_no_update
    BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION audit_event_append_only();

CREATE TRIGGER audit_event_no_truncate
    BEFORE TRUNCATE ON audit_event
    FOR EACH STATEMENT EXECUTE FUNCTION audit_event_append_only();

REVOKE UPDATE, DELETE, TRUNCATE ON audit_event FROM PUBLIC;

CREATE TABLE IF NOT EXISTS app.session_fork_idempotency
(
    user_id           TEXT        NOT NULL,
    source_session_id TEXT        NOT NULL,
    idempotency_key   TEXT        NOT NULL,
    request_hash      TEXT        NOT NULL,
    child_session_id  TEXT        NOT NULL,
    response_json     TEXT        NOT NULL,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, source_session_id, idempotency_key)
);

CREATE INDEX IF NOT EXISTS session_fork_idempotency_created_idx
    ON app.session_fork_idempotency (created_at);

CREATE INDEX IF NOT EXISTS commands_session_status_idx
    ON messaging.commands (session_id, status) WHERE status = 'pending';

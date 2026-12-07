CREATE TABLE IF NOT EXISTS app.sandbox_events
(
    id            TEXT PRIMARY KEY,
    sandbox_id    TEXT        NOT NULL,
    session_id    TEXT,
    user_id       TEXT,
    provider_type TEXT        NOT NULL,
    sandbox_kind  TEXT,
    event_type    TEXT        NOT NULL,
    severity      TEXT        NOT NULL,
    failure_code  TEXT,
    summary       TEXT        NOT NULL,
    pod_name      TEXT,
    pod_phase     TEXT,
    exit_code     INTEGER,
    restart_count INTEGER,
    k8s_reason    TEXT,
    server_pod    TEXT,
    actor_user_id TEXT,
    detail_json   TEXT,
    created_at    TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS sandbox_events_created_idx
    ON app.sandbox_events (created_at DESC);

CREATE INDEX IF NOT EXISTS sandbox_events_sandbox_created_idx
    ON app.sandbox_events (sandbox_id, created_at DESC);

CREATE INDEX IF NOT EXISTS sandbox_events_session_created_idx
    ON app.sandbox_events (session_id, created_at DESC)
    WHERE session_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS sandbox_events_failure_created_idx
    ON app.sandbox_events (failure_code, created_at DESC)
    WHERE failure_code IS NOT NULL;

ALTER TABLE app.agent_runs
    ADD COLUMN IF NOT EXISTS outcome_evaluation JSONB,
    ADD COLUMN IF NOT EXISTS stage_latencies_ms JSONB,
    ADD COLUMN IF NOT EXISTS cached_tokens BIGINT,
    ADD COLUMN IF NOT EXISTS cost_usd DOUBLE PRECISION,
    ADD COLUMN IF NOT EXISTS budget_exhausted BOOLEAN DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS app.agent_run_requests (
    id TEXT PRIMARY KEY,
    caller_user_id TEXT NOT NULL,
    agent_id TEXT NOT NULL,
    idempotency_key TEXT NOT NULL,
    payload_hash TEXT NOT NULL,
    run_id TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_agent_run_requests_scope
    ON app.agent_run_requests (caller_user_id, agent_id, idempotency_key);
CREATE INDEX IF NOT EXISTS idx_agent_run_requests_expires_at
    ON app.agent_run_requests (expires_at);

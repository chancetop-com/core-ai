CREATE TABLE IF NOT EXISTS app.event_log
(
    event_id            TEXT PRIMARY KEY,
    subject_type        TEXT        NOT NULL,
    subject_id          TEXT        NOT NULL,
    subject_seq         BIGINT      NOT NULL,
    event_type          TEXT        NOT NULL,
    dedupe_key          TEXT,
    schema_version      INT         NOT NULL DEFAULT 1,
    payload             JSONB       NOT NULL,
    attributes          JSONB       NOT NULL DEFAULT '{}'::jsonb,
    causal_depth        INT         NOT NULL DEFAULT 0,
    root_correlation_id TEXT,
    occurred_at         TIMESTAMPTZ NOT NULL,
    recorded_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS event_log_subject_seq_uidx
    ON app.event_log (subject_type, subject_id, subject_seq);
CREATE UNIQUE INDEX IF NOT EXISTS event_log_dedupe_uidx
    ON app.event_log (subject_type, subject_id, dedupe_key) WHERE dedupe_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS event_log_subject_type_idx
    ON app.event_log (subject_type, subject_id, event_type, subject_seq);
CREATE INDEX IF NOT EXISTS event_log_recorded_idx
    ON app.event_log (recorded_at);

CREATE TABLE IF NOT EXISTS app.event_subscriptions
(
    subscription_id     TEXT PRIMARY KEY,
    subscriber_kind     TEXT        NOT NULL CHECK (subscriber_kind IN ('SESSION', 'AGENT')),
    subscriber_id       TEXT        NOT NULL,
    owner_user_id       TEXT        NOT NULL,
    target_subject_type TEXT        NOT NULL,
    target_subject_id   TEXT        NOT NULL,
    event_types         JSONB       NOT NULL,
    filter              JSONB       NOT NULL DEFAULT '{}'::jsonb,
    mode                TEXT        NOT NULL DEFAULT 'ONCE' CHECK (mode IN ('ONCE', 'RECURRING')),
    instruction         TEXT        NOT NULL DEFAULT '',
    original_task       TEXT,
    notify_on_expiry    BOOLEAN     NOT NULL DEFAULT FALSE,
    state               TEXT        NOT NULL DEFAULT 'ACTIVE'
                        CHECK (state IN ('ACTIVE', 'MATCHED', 'CANCELLED', 'EXPIRED')),
    causation_depth     INT         NOT NULL DEFAULT 0,
    root_correlation_id TEXT,
    after_seq           BIGINT      NOT NULL DEFAULT 0,
    last_matched_seq    BIGINT      NOT NULL DEFAULT 0,
    idempotency_key     TEXT,
    created_by_run_id   TEXT,
    matched_event_id    TEXT,
    matched_at          TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at          TIMESTAMPTZ NOT NULL,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS event_subs_idem_uidx
    ON app.event_subscriptions (owner_user_id, idempotency_key) WHERE idempotency_key IS NOT NULL;
CREATE INDEX IF NOT EXISTS event_subs_match_idx
    ON app.event_subscriptions (target_subject_type, target_subject_id, state, expires_at);
CREATE INDEX IF NOT EXISTS event_subs_subscriber_idx
    ON app.event_subscriptions (subscriber_kind, subscriber_id, created_at DESC);
CREATE INDEX IF NOT EXISTS event_subs_expire_idx
    ON app.event_subscriptions (expires_at) WHERE state = 'ACTIVE';
CREATE INDEX IF NOT EXISTS event_subs_cycle_idx
    ON app.event_subscriptions (owner_user_id, target_subject_type, target_subject_id, subscriber_kind, subscriber_id)
    WHERE state = 'ACTIVE';
CREATE INDEX IF NOT EXISTS event_subs_corr_idx
    ON app.event_subscriptions (root_correlation_id) WHERE root_correlation_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS app.event_deliveries
(
    delivery_id         TEXT PRIMARY KEY,
    subscription_id     TEXT        NOT NULL REFERENCES app.event_subscriptions (subscription_id),
    event_id            TEXT        NOT NULL REFERENCES app.event_log (event_id),
    event_subject_seq   BIGINT      NOT NULL,
    state               TEXT        NOT NULL DEFAULT 'PENDING'
                        CHECK (state IN ('PENDING', 'SENDING', 'DISPATCHED', 'FAILED', 'CANCELLED', 'DEAD_LETTER')),
    attempts            INT         NOT NULL DEFAULT 0,
    root_correlation_id TEXT,
    causal_depth        INT         NOT NULL DEFAULT 0,
    available_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_until         TIMESTAMPTZ,
    owner_instance      TEXT,
    trigger_kind        TEXT,
    trigger_ref         TEXT,
    consumed_at         TIMESTAMPTZ,
    enqueued_at         TIMESTAMPTZ,
    last_error          TEXT,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    dispatched_at       TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS event_deliveries_pair_uidx
    ON app.event_deliveries (subscription_id, event_id);
CREATE INDEX IF NOT EXISTS event_deliveries_due_idx
    ON app.event_deliveries (available_at, created_at) WHERE state = 'PENDING';
CREATE INDEX IF NOT EXISTS event_deliveries_lease_idx
    ON app.event_deliveries (lease_until) WHERE state = 'SENDING';
CREATE INDEX IF NOT EXISTS event_deliveries_sub_idx
    ON app.event_deliveries (subscription_id, event_subject_seq);
CREATE INDEX IF NOT EXISTS event_deliveries_trigger_ref_idx
    ON app.event_deliveries (trigger_kind, trigger_ref) WHERE trigger_ref IS NOT NULL;
CREATE INDEX IF NOT EXISTS event_deliveries_corr_idx
    ON app.event_deliveries (root_correlation_id) WHERE root_correlation_id IS NOT NULL;

ALTER TABLE app.agent_runs ADD COLUMN IF NOT EXISTS idempotency_key TEXT;
CREATE UNIQUE INDEX IF NOT EXISTS agent_runs_idempotency_uidx
    ON app.agent_runs (idempotency_key) WHERE idempotency_key IS NOT NULL;
ALTER TABLE app.agent_runs ADD COLUMN IF NOT EXISTS parent_run_id TEXT;
ALTER TABLE app.agent_runs ADD COLUMN IF NOT EXISTS parent_session_id TEXT;

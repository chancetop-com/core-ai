CREATE TABLE IF NOT EXISTS app.async_kafka_control (
    singleton                    SMALLINT    PRIMARY KEY CHECK (singleton = 1),
    revision                     BIGINT      NOT NULL DEFAULT 0,
    enabled                      BOOLEAN     NOT NULL DEFAULT false,
    inbound_enabled              BOOLEAN     NOT NULL DEFAULT false,
    outbound_enabled             BOOLEAN     NOT NULL DEFAULT true,
    cluster_id                   TEXT,
    bootstrap_servers            TEXT,
    security_protocol            TEXT        NOT NULL DEFAULT 'PLAINTEXT',
    sasl_mechanism               TEXT,
    sasl_username                TEXT,
    sasl_password_enc            TEXT,
    request_topic                TEXT,
    result_topic                 TEXT,
    consumer_group_id            TEXT        NOT NULL DEFAULT 'core-ai-server-async-v1',
    default_max_pending_per_biz  INT         NOT NULL DEFAULT 200 CHECK (default_max_pending_per_biz > 0),
    default_max_inflight_per_biz INT         NOT NULL DEFAULT 10 CHECK (default_max_inflight_per_biz > 0),
    updated_by                   TEXT,
    updated_at                   TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO app.async_kafka_control (singleton) VALUES (1) ON CONFLICT DO NOTHING;

CREATE TABLE IF NOT EXISTS app.async_config_audit (
    revision        BIGINT      PRIMARY KEY,
    actor_id        TEXT        NOT NULL,
    change_kind     TEXT        NOT NULL,
    safe_diff       JSONB       NOT NULL,
    changed_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS app.async_kafka_pod (
    pod_instance        TEXT        PRIMARY KEY,
    desired_revision    BIGINT      NOT NULL DEFAULT 0,
    applied_revision    BIGINT      NOT NULL DEFAULT 0,
    inbound_phase       TEXT        NOT NULL,
    outbound_phase      TEXT        NOT NULL,
    safe_error_code     TEXT,
    heartbeat_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS app.async_invocation (
    id                        TEXT        PRIMARY KEY,
    business_user_id          TEXT        NOT NULL,
    effective_user_id         TEXT        NOT NULL,
    source                    TEXT        NOT NULL CHECK (source IN ('HTTP', 'KAFKA')),
    request_id                TEXT        NOT NULL,
    request_hash              TEXT        NOT NULL,
    correlation_id            TEXT,
    target_type               TEXT        NOT NULL CHECK (target_type IN ('AGENT', 'LLM_CALL')),
    target_id                 TEXT        NOT NULL,
    notify_mode               TEXT        NOT NULL CHECK (notify_mode IN ('POLL_ONLY', 'KAFKA')),
    result_topic              TEXT,
    run_id                    TEXT        UNIQUE REFERENCES app.agent_runs(id),
    trace_id                  TEXT,
    state                     TEXT        NOT NULL CHECK (state IN (
                                  'QUEUED', 'LEASED', 'RUNNING', 'CANCEL_REQUESTED',
                                  'SUCCEEDED', 'FAILED', 'TIMED_OUT', 'CANCELLED', 'UNKNOWN', 'REJECTED'
                              )),
    state_version             INT         NOT NULL DEFAULT 1,
    epoch                     BIGINT      NOT NULL DEFAULT 0,
    owner_instance            TEXT,
    lease_until               TIMESTAMPTZ,
    attempts                  INT         NOT NULL DEFAULT 0,
    available_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    deadline_at               TIMESTAMPTZ,
    execution_started_at      TIMESTAMPTZ,
    cancel_requested_at       TIMESTAMPTZ,
    finished_at               TIMESTAMPTZ,
    output                    TEXT,
    output_file_id            TEXT,
    output_truncated          BOOLEAN     NOT NULL DEFAULT false,
    error_code                TEXT,
    error_message             TEXT,
    retryable                 BOOLEAN,
    effects_may_have_occurred BOOLEAN     NOT NULL DEFAULT false,
    token_input               BIGINT,
    token_output              BIGINT,
    metadata_json             JSONB,
    artifacts_json            JSONB,
    dispatch_payload          JSONB,
    created_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
    retain_until              TIMESTAMPTZ NOT NULL DEFAULT now() + INTERVAL '90 days',
    CHECK ((run_id IS NULL) = (state = 'REJECTED')),
    CHECK ((owner_instance IS NULL) = (lease_until IS NULL))
);

CREATE UNIQUE INDEX IF NOT EXISTS async_invocation_idempotency_uidx
    ON app.async_invocation (business_user_id, effective_user_id, request_id);
CREATE INDEX IF NOT EXISTS async_invocation_ready_idx
    ON app.async_invocation (business_user_id, state, available_at, created_at)
    WHERE state = 'QUEUED';
CREATE INDEX IF NOT EXISTS async_invocation_lease_idx
    ON app.async_invocation (lease_until)
    WHERE state IN ('LEASED', 'RUNNING', 'CANCEL_REQUESTED');
CREATE INDEX IF NOT EXISTS async_invocation_corr_idx
    ON app.async_invocation (business_user_id, correlation_id, created_at DESC)
    WHERE correlation_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS async_invocation_active_biz_idx
    ON app.async_invocation (business_user_id, state)
    WHERE state IN ('QUEUED', 'LEASED', 'RUNNING', 'CANCEL_REQUESTED');

CREATE TABLE IF NOT EXISTS app.async_inbox (
    cluster_id       TEXT        NOT NULL,
    topic_name       TEXT        NOT NULL,
    partition_no     INT         NOT NULL,
    record_offset    BIGINT      NOT NULL,
    business_user_id TEXT,
    request_id       TEXT,
    disposition      TEXT        NOT NULL,
    safe_error_code  TEXT,
    payload_hash     TEXT,
    payload_preview  TEXT,
    recorded_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (cluster_id, topic_name, partition_no, record_offset)
);
CREATE INDEX IF NOT EXISTS async_inbox_quarantine_idx
    ON app.async_inbox (recorded_at DESC) WHERE disposition = 'QUARANTINED';

CREATE TABLE IF NOT EXISTS app.async_outbox (
    event_id         TEXT        PRIMARY KEY,
    dedupe_key       TEXT        NOT NULL UNIQUE,
    invocation_id    TEXT        NOT NULL,
    business_user_id TEXT        NOT NULL,
    target_type      TEXT        NOT NULL,
    target_id        TEXT        NOT NULL,
    destination      TEXT        NOT NULL,
    partition_key    TEXT        NOT NULL,
    event_type       TEXT        NOT NULL,
    status_label     TEXT        NOT NULL,
    payload_json     JSONB       NOT NULL,
    state            TEXT        NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING', 'SENDING', 'SENT', 'BLOCKED')),
    epoch            BIGINT      NOT NULL DEFAULT 0,
    owner_instance   TEXT,
    lease_until      TIMESTAMPTZ,
    attempts         INT         NOT NULL DEFAULT 0,
    available_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    sent_at          TIMESTAMPTZ,
    broker_partition INT,
    broker_offset    BIGINT,
    safe_error_code  TEXT
);
CREATE INDEX IF NOT EXISTS async_outbox_ready_idx
    ON app.async_outbox (available_at, created_at) WHERE state = 'PENDING';
CREATE INDEX IF NOT EXISTS async_outbox_lease_idx
    ON app.async_outbox (lease_until) WHERE state = 'SENDING';

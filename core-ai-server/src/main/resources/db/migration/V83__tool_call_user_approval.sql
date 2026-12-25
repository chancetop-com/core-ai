-- Tool call user approval: host-agnostic tables supporting AGENT_RUN and SESSION hosts
CREATE TABLE IF NOT EXISTS app.tool_approvals
(
    approval_id              TEXT        PRIMARY KEY,
    host_type                TEXT        NOT NULL
                             CHECK (host_type IN ('AGENT_RUN', 'SESSION')),
    host_id                  TEXT        NOT NULL,
    run_id                   TEXT        REFERENCES app.agent_runs (id) ON DELETE CASCADE,
    session_id               TEXT,
    invocation_id            TEXT,
    a2a_task_id              TEXT,
    agent_id                 TEXT,
    initiator_user_id        TEXT        NOT NULL,
    expected_approver_id     TEXT        NOT NULL,
    call_id                  TEXT        NOT NULL,
    tool_name                TEXT        NOT NULL,
    tool_source_type         TEXT        NOT NULL,
    tool_namespace           TEXT,
    tool_display_source      TEXT,
    matched_ref_id           TEXT,
    canonical_args_json      TEXT        NOT NULL,
    args_sha256              TEXT        NOT NULL,
    status                   TEXT        NOT NULL DEFAULT 'PENDING'
                             CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'CANCELLED')),
    execution_state          TEXT        NOT NULL DEFAULT 'NOT_STARTED'
                             CHECK (execution_state IN ('NOT_STARTED', 'EXECUTING', 'EXECUTED', 'SKIPPED', 'EXECUTION_UNKNOWN')),
    decided_by               TEXT,
    decided_channel          TEXT
                             CHECK (decided_channel IS NULL OR decided_channel IN ('CAPABILITY_URL_AUTHED', 'USER_SESSION', 'API_KEY', 'A2A_REPLY', 'SYSTEM_EXPIRY', 'SYSTEM_CANCEL')),
    decided_key_id           TEXT,
    decided_token_id         TEXT,
    decided_ip               TEXT,
    decision_reason          TEXT,
    decision_external_ref    TEXT,
    business_guide_url       TEXT,
    decided_at               TIMESTAMPTZ,
    execution_started_at     TIMESTAMPTZ,
    executed_at              TIMESTAMPTZ,
    execution_error          TEXT,
    wait_expires_at          TIMESTAMPTZ,
    on_wait_timeout          TEXT        NOT NULL DEFAULT 'TERMINATE_TIMEOUT'
                             CHECK (on_wait_timeout IN ('TERMINATE_TIMEOUT', 'REJECT_AND_CONTINUE')),
    created_at               TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (
        (host_type = 'AGENT_RUN' AND run_id IS NOT NULL AND host_id = run_id)
        OR (host_type = 'SESSION' AND session_id IS NOT NULL AND host_id = session_id)
    )
);

CREATE UNIQUE INDEX IF NOT EXISTS tool_approvals_host_pending_uidx
    ON app.tool_approvals (host_type, host_id) WHERE status = 'PENDING';
CREATE INDEX IF NOT EXISTS tool_approvals_host_created_idx
    ON app.tool_approvals (host_type, host_id, created_at DESC);
CREATE INDEX IF NOT EXISTS tool_approvals_expire_idx
    ON app.tool_approvals (wait_expires_at) WHERE status = 'PENDING' AND wait_expires_at IS NOT NULL;
CREATE INDEX IF NOT EXISTS tool_approvals_approver_pending_idx
    ON app.tool_approvals (expected_approver_id, created_at DESC) WHERE status = 'PENDING';
CREATE INDEX IF NOT EXISTS tool_approvals_host_call_idx
    ON app.tool_approvals (host_type, host_id, call_id) WHERE status = 'PENDING';
CREATE INDEX IF NOT EXISTS tool_approvals_external_ref_idx
    ON app.tool_approvals (decision_external_ref) WHERE decision_external_ref IS NOT NULL;

CREATE TABLE IF NOT EXISTS app.tool_approval_tokens
(
    token_id                 TEXT        PRIMARY KEY,
    approval_id              TEXT        NOT NULL REFERENCES app.tool_approvals (approval_id) ON DELETE CASCADE,
    token_hash               TEXT        NOT NULL,
    issued_by                TEXT        NOT NULL,
    issued_channel           TEXT        NOT NULL
                             CHECK (issued_channel IN ('SYNC_CALL', 'AUTH_URL_API')),
    expires_at               TIMESTAMPTZ NOT NULL,
    consumed_at              TIMESTAMPTZ,
    revoked_at               TIMESTAMPTZ,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS tool_approval_tokens_hash_uidx
    ON app.tool_approval_tokens (token_hash);
CREATE INDEX IF NOT EXISTS tool_approval_tokens_active_idx
    ON app.tool_approval_tokens (approval_id)
    WHERE consumed_at IS NULL AND revoked_at IS NULL;
CREATE INDEX IF NOT EXISTS tool_approval_tokens_expires_idx
    ON app.tool_approval_tokens (expires_at);

CREATE TABLE IF NOT EXISTS app.tool_approval_checkpoints
(
    host_type                TEXT        NOT NULL
                             CHECK (host_type IN ('AGENT_RUN', 'SESSION')),
    host_id                  TEXT        NOT NULL,
    run_id                   TEXT        REFERENCES app.agent_runs (id) ON DELETE CASCADE,
    session_id               TEXT,
    invocation_id            TEXT,
    a2a_task_id              TEXT,
    session_turn_id          TEXT,
    session_command_mode     TEXT,
    approval_id              TEXT        NOT NULL REFERENCES app.tool_approvals (approval_id),
    checkpoint_version       INT         NOT NULL DEFAULT 1,
    original_input           TEXT        NOT NULL,
    agent_persistence_json   TEXT        NOT NULL,
    harness_state_json       TEXT        NOT NULL DEFAULT '{}',
    definition_snapshot_json TEXT        NOT NULL,
    pending_call_json        TEXT        NOT NULL,
    remaining_calls_json     TEXT        NOT NULL DEFAULT '[]',
    runtime_variables_json   TEXT        NOT NULL DEFAULT '{}',
    attachments_json         TEXT,
    channel_target_json      TEXT,
    turns_used               INT         NOT NULL DEFAULT 0,
    active_elapsed_ms        BIGINT      NOT NULL DEFAULT 0,
    paused_at                TIMESTAMPTZ NOT NULL DEFAULT now(),
    token_input              BIGINT      NOT NULL DEFAULT 0,
    token_output             BIGINT      NOT NULL DEFAULT 0,
    token_cached             BIGINT      NOT NULL DEFAULT 0,
    cost_usd                 DOUBLE PRECISION NOT NULL DEFAULT 0,
    parent_trace_id          TEXT,
    parent_span_id           TEXT,
    resume_state             TEXT        NOT NULL DEFAULT 'WAITING'
                             CHECK (resume_state IN ('WAITING', 'READY', 'CLAIMED', 'COMPLETED', 'FAILED', 'CANCELLED')),
    resume_owner_pod         TEXT,
    resume_lease_until       TIMESTAMPTZ,
    resume_epoch             BIGINT      NOT NULL DEFAULT 0,
    resume_attempts          INT         NOT NULL DEFAULT 0,
    last_error               TEXT,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (host_type, host_id),
    CHECK (
        (host_type = 'AGENT_RUN' AND run_id IS NOT NULL AND host_id = run_id)
        OR (host_type = 'SESSION' AND session_id IS NOT NULL AND host_id = session_id)
    )
);

CREATE INDEX IF NOT EXISTS tool_approval_checkpoints_ready_idx
    ON app.tool_approval_checkpoints (updated_at ASC)
    WHERE resume_state = 'READY' AND invocation_id IS NULL;
CREATE INDEX IF NOT EXISTS tool_approval_checkpoints_lease_idx
    ON app.tool_approval_checkpoints (resume_lease_until)
    WHERE resume_state = 'CLAIMED' AND invocation_id IS NULL;

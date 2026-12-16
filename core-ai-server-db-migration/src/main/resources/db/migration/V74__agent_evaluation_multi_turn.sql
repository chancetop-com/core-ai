ALTER TABLE app.eval_trials
    ADD COLUMN IF NOT EXISTS completed_user_turns     INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS conversation_stop_reason TEXT,
    ADD COLUMN IF NOT EXISTS trial_deadline_at        TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS eval_trials_awaiting_next_turn_idx
    ON app.eval_trials (run_id, status)
    WHERE status = 'AWAITING_NEXT_TURN';

CREATE TABLE IF NOT EXISTS app.eval_trial_turns
(
    id                   TEXT PRIMARY KEY,
    trial_id             TEXT        NOT NULL,
    turn_index           INTEGER     NOT NULL,
    user_message         TEXT        NOT NULL,
    user_source          TEXT        NOT NULL,
    agent_run_id         TEXT,
    execution_result     TEXT,
    agent_output         TEXT,
    turn_trace_json      JSONB,
    usage_json           JSONB,
    simulator_usage_json JSONB,
    simulator_signal     TEXT,
    simulator_reason     TEXT,
    error                TEXT,
    created_at           TIMESTAMPTZ NOT NULL,
    completed_at         TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS eval_trial_turns_unique_turn
    ON app.eval_trial_turns (trial_id, turn_index);

CREATE INDEX IF NOT EXISTS eval_trial_turns_agent_run_idx
    ON app.eval_trial_turns (agent_run_id)
    WHERE agent_run_id IS NOT NULL;

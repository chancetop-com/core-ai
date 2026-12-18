ALTER TABLE app.eval_runs
    ADD COLUMN IF NOT EXISTS run_mode TEXT NOT NULL DEFAULT 'OFFLINE',
    ADD COLUMN IF NOT EXISTS regrade_of_run_id TEXT;

CREATE INDEX IF NOT EXISTS eval_runs_regrade_idx
    ON app.eval_runs (regrade_of_run_id)
    WHERE regrade_of_run_id IS NOT NULL;

ALTER TABLE app.eval_trials
    ADD COLUMN IF NOT EXISTS turn_count INTEGER,
    ADD COLUMN IF NOT EXISTS active_grading_id TEXT,
    ADD COLUMN IF NOT EXISTS simulator_usage_json JSONB,
    ADD COLUMN IF NOT EXISTS judge_usage_json JSONB;

CREATE INDEX IF NOT EXISTS eval_trials_executing_agent_run_idx
    ON app.eval_trials (status, agent_run_id)
    WHERE status = 'EXECUTING';

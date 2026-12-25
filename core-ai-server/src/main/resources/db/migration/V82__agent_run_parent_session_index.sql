CREATE INDEX IF NOT EXISTS agent_runs_parent_session_idx
    ON app.agent_runs (parent_session_id, agent_id, started_at DESC) WHERE parent_session_id IS NOT NULL;

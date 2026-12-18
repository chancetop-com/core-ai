ALTER TABLE app.eval_dataset_revisions
    ADD COLUMN IF NOT EXISTS request_key  TEXT,
    ADD COLUMN IF NOT EXISTS request_hash TEXT;

CREATE UNIQUE INDEX IF NOT EXISTS eval_dataset_revisions_request_key
    ON app.eval_dataset_revisions (evaluation_id, created_by, request_key)
    WHERE request_key IS NOT NULL;

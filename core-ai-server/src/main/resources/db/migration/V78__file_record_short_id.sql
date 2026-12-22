ALTER TABLE app.file_records ADD COLUMN IF NOT EXISTS short_id TEXT;

CREATE UNIQUE INDEX IF NOT EXISTS file_records_short_id_idx
    ON app.file_records (short_id)
    WHERE short_id IS NOT NULL;

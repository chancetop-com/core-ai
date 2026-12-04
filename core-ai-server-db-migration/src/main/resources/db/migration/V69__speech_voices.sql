-- Cloned (Azure Personal Voice) voice profiles. Raw consent/sample audio is never stored; this table
-- only holds the ownership, lifecycle state and the provider handles needed to synthesize and clean up.
CREATE TABLE IF NOT EXISTS app.speech_voices
(
    id                      TEXT PRIMARY KEY,
    owner_user_id           TEXT        NOT NULL,
    display_name            TEXT        NOT NULL,
    description             TEXT,
    provider                TEXT        NOT NULL,
    azure_region            TEXT        NOT NULL,
    azure_endpoint          TEXT,
    azure_project_id        TEXT        NOT NULL,
    azure_consent_id        TEXT        NOT NULL,
    azure_personal_voice_id TEXT,
    speaker_profile_id      TEXT,
    consent_status          TEXT,
    consent_failure_code    TEXT,
    consent_cleaned_at      TIMESTAMPTZ,
    base_model              TEXT        NOT NULL,
    locale                  TEXT        NOT NULL,
    voice_talent_name       TEXT        NOT NULL,
    company_name            TEXT        NOT NULL,
    sample_count            INTEGER     NOT NULL,
    sample_total_bytes      BIGINT      NOT NULL,
    status                  TEXT        NOT NULL,
    failure_code            TEXT,
    failure_message         TEXT,
    last_refreshed_at       TIMESTAMPTZ,
    created_at              TIMESTAMPTZ NOT NULL,
    updated_at              TIMESTAMPTZ NOT NULL,
    deleted_at              TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS speech_voices_owner_active_idx
    ON app.speech_voices (owner_user_id, created_at DESC)
    WHERE deleted_at IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS speech_voices_owner_name_active_uq
    ON app.speech_voices (owner_user_id, lower(display_name))
    WHERE deleted_at IS NULL AND status <> 'FAILED';

CREATE INDEX IF NOT EXISTS speech_voices_status_updated_idx
    ON app.speech_voices (status, updated_at)
    WHERE deleted_at IS NULL AND status IN ('CREATING_CONSENT', 'CREATING_VOICE', 'DELETING');
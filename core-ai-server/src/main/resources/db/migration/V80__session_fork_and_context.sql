ALTER TABLE app.chat_sessions
    ADD COLUMN IF NOT EXISTS forked_from_session_id       TEXT,
    ADD COLUMN IF NOT EXISTS forked_from_turn_id          TEXT,
    ADD COLUMN IF NOT EXISTS forked_from_message_seq      BIGINT,
    ADD COLUMN IF NOT EXISTS fork_source                  TEXT,
    ADD COLUMN IF NOT EXISTS forked_from_share_id         TEXT,
    ADD COLUMN IF NOT EXISTS forked_at                    TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS detached_no_tools            BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS internal_access_scope        TEXT,
    ADD COLUMN IF NOT EXISTS inherited_knowledge_base_ids JSONB;

CREATE INDEX IF NOT EXISTS chat_sessions_forked_from_idx
    ON app.chat_sessions (forked_from_session_id) WHERE forked_from_session_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS app.session_turns
(
    id                     TEXT        PRIMARY KEY,
    session_id             TEXT        NOT NULL,
    turn_seq               BIGINT      NOT NULL,
    status                 TEXT        NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'CANCELLED', 'FAILED')),
    display_user_seqs_json TEXT,
    display_agent_seq      BIGINT,
    first_llm_seq          BIGINT,
    last_llm_seq           BIGINT,
    rewound                BOOLEAN     NOT NULL DEFAULT FALSE,
    is_legacy_baseline     BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at           TIMESTAMPTZ,
    CONSTRAINT uq_session_turns_session_seq UNIQUE (session_id, turn_seq),
    CONSTRAINT uq_session_turns_session_id_id UNIQUE (session_id, id),
    CONSTRAINT ck_session_turns_completed CHECK (
        status <> 'COMPLETED' OR (display_agent_seq IS NOT NULL AND last_llm_seq IS NOT NULL AND completed_at IS NOT NULL)
    )
);

CREATE INDEX IF NOT EXISTS session_turns_session_status_idx
    ON app.session_turns (session_id, status, turn_seq DESC);
CREATE UNIQUE INDEX IF NOT EXISTS uq_session_turns_session_agent_seq
    ON app.session_turns (session_id, display_agent_seq) WHERE display_agent_seq IS NOT NULL;

CREATE TABLE IF NOT EXISTS app.session_llm_messages
(
    id             TEXT        PRIMARY KEY,
    session_id     TEXT        NOT NULL,
    turn_id        TEXT        NOT NULL,
    seq            BIGINT      NOT NULL,
    role           TEXT        NOT NULL CHECK (role IN ('SYSTEM', 'USER', 'ASSISTANT', 'TOOL')),
    schema_version INTEGER     NOT NULL,
    payload_json   TEXT        NOT NULL,
    blob_ref       TEXT,
    inherited      BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_session_llm_messages_session_seq UNIQUE (session_id, seq),
    CONSTRAINT fk_session_llm_messages_turn FOREIGN KEY (session_id, turn_id)
        REFERENCES app.session_turns (session_id, id)
);

CREATE INDEX IF NOT EXISTS session_llm_messages_session_turn_idx
    ON app.session_llm_messages (session_id, turn_id, seq);

CREATE TABLE IF NOT EXISTS app.session_context_views
(
    id                      TEXT        PRIMARY KEY,
    session_id              TEXT        NOT NULL,
    view_seq                BIGINT      NOT NULL,
    after_turn_id           TEXT        NOT NULL,
    after_llm_seq           BIGINT      NOT NULL,
    view_type               TEXT        NOT NULL CHECK (view_type IN ('AUTO_COMPRESSION', 'FORCE_COMPRESSION', 'MANUAL_COMPACT')),
    synthetic_messages_json TEXT        NOT NULL,
    kept_message_ids_json   TEXT        NOT NULL,
    invalidated_by_rewind   BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_session_context_views_session_seq UNIQUE (session_id, view_seq),
    CONSTRAINT fk_session_context_views_turn FOREIGN KEY (session_id, after_turn_id)
        REFERENCES app.session_turns (session_id, id)
);

CREATE INDEX IF NOT EXISTS session_context_views_session_seq_idx
    ON app.session_context_views (session_id, after_llm_seq DESC, view_seq DESC);

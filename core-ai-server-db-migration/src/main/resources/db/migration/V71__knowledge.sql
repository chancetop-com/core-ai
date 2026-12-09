-- Knowledge base: shared Markdown spaces read by server chat agents and core-ai-cli.
-- Design: docs/cn/design-knowledge-base.md

CREATE SCHEMA IF NOT EXISTS knowledge;

-- Weighted lexical vector built inside PostgreSQL, so application SQL never embeds string literals.
CREATE OR REPLACE FUNCTION knowledge.build_tsv(p_title TEXT, p_heading TEXT, p_content TEXT)
RETURNS tsvector LANGUAGE sql IMMUTABLE AS $$
    SELECT setweight(to_tsvector('english', coalesce(p_title, '')), 'A')
        || setweight(to_tsvector('simple', coalesce(p_title, '')), 'A')
        || setweight(to_tsvector('english', coalesce(p_heading, '')), 'B')
        || setweight(to_tsvector('simple', coalesce(p_heading, '')), 'B')
        || setweight(to_tsvector('english', coalesce(p_content, '')), 'C')
        || setweight(to_tsvector('simple', coalesce(p_content, '')), 'C');
$$;

CREATE OR REPLACE FUNCTION knowledge.build_tsquery(p_query TEXT)
RETURNS tsquery LANGUAGE sql IMMUTABLE AS $$
    SELECT websearch_to_tsquery('english', coalesce(p_query, ''))
        || websearch_to_tsquery('simple', coalesce(p_query, ''));
$$;

CREATE TABLE IF NOT EXISTS knowledge.knowledge_bases
(
    id                 TEXT PRIMARY KEY,
    name               TEXT        NOT NULL,
    description        TEXT,
    owner_user_id      TEXT        NOT NULL,
    visibility         TEXT        NOT NULL DEFAULT 'PRIVATE',
    allow_cli_access   BOOLEAN     NOT NULL DEFAULT FALSE,
    pinned_budget      INTEGER     NOT NULL DEFAULT 4000,
    default_stale_days INTEGER,
    status             TEXT        NOT NULL DEFAULT 'ACTIVE',
    created_at         TIMESTAMPTZ NOT NULL,
    updated_at         TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS ix_kb_owner
    ON knowledge.knowledge_bases (owner_user_id, updated_at DESC);

CREATE UNIQUE INDEX IF NOT EXISTS ux_kb_owner_name
    ON knowledge.knowledge_bases (owner_user_id, name)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS knowledge.kb_members
(
    kb_id      TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    user_id    TEXT        NOT NULL,
    role       TEXT        NOT NULL,
    created_by TEXT        NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (kb_id, user_id)
);

CREATE INDEX IF NOT EXISTS ix_kb_members_user
    ON knowledge.kb_members (user_id, kb_id);

CREATE TABLE IF NOT EXISTS knowledge.documents
(
    id              TEXT PRIMARY KEY,
    kb_id           TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    path            TEXT        NOT NULL,
    doc_type        TEXT        NOT NULL DEFAULT 'Note',
    managed_by      TEXT        NOT NULL DEFAULT 'NATIVE',
    title           TEXT        NOT NULL,
    summary         TEXT,
    content         TEXT        NOT NULL DEFAULT '',
    content_sha256  TEXT        NOT NULL,
    version         INTEGER     NOT NULL DEFAULT 1,
    source_version  BIGINT,
    source_url      TEXT,
    source_ref      TEXT,
    stale_after     DATE,
    verified_by     TEXT,
    verified_at     TIMESTAMPTZ,
    pinned          BOOLEAN     NOT NULL DEFAULT FALSE,
    pinned_priority INTEGER     NOT NULL DEFAULT 100,
    status          TEXT        NOT NULL,
    char_count      INTEGER     NOT NULL DEFAULT 0,
    read_count      INTEGER     NOT NULL DEFAULT 0,
    last_read_at    TIMESTAMPTZ,
    created_by      TEXT        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    updated_by      TEXT        NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_kb_documents_path
    ON knowledge.documents (kb_id, path)
    WHERE status <> 'ARCHIVED';

CREATE INDEX IF NOT EXISTS ix_kb_documents_tree
    ON knowledge.documents (kb_id, status, path);

CREATE INDEX IF NOT EXISTS ix_kb_documents_pinned
    ON knowledge.documents (kb_id, pinned_priority, path)
    WHERE pinned AND status = 'PUBLISHED';

CREATE TABLE IF NOT EXISTS knowledge.document_revisions
(
    document_id TEXT        NOT NULL REFERENCES knowledge.documents (id) ON DELETE CASCADE,
    kb_id       TEXT        NOT NULL,
    version     INTEGER     NOT NULL,
    path        TEXT        NOT NULL,
    title       TEXT        NOT NULL,
    content     TEXT        NOT NULL,
    status      TEXT        NOT NULL,
    change_note TEXT,
    source_ref  TEXT,
    changed_by  TEXT        NOT NULL,
    changed_at  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (document_id, version)
);

CREATE INDEX IF NOT EXISTS ix_kb_revisions_kb
    ON knowledge.document_revisions (kb_id, changed_at DESC);

CREATE TABLE IF NOT EXISTS knowledge.sections
(
    id           TEXT PRIMARY KEY,
    kb_id        TEXT     NOT NULL,
    document_id  TEXT     NOT NULL REFERENCES knowledge.documents (id) ON DELETE CASCADE,
    ordinal      INTEGER  NOT NULL,
    heading_path TEXT,
    content      TEXT     NOT NULL,
    search_text  TEXT     NOT NULL,
    search_tsv   tsvector NOT NULL,
    start_line   INTEGER  NOT NULL,
    end_line     INTEGER  NOT NULL
);

CREATE INDEX IF NOT EXISTS ix_kb_sections_doc
    ON knowledge.sections (document_id, ordinal);

CREATE INDEX IF NOT EXISTS ix_kb_sections_kb
    ON knowledge.sections (kb_id, document_id);

CREATE INDEX IF NOT EXISTS ix_kb_sections_tsv
    ON knowledge.sections USING gin (search_tsv);

CREATE INDEX IF NOT EXISTS ix_kb_sections_trgm
    ON knowledge.sections USING gin (search_text gin_trgm_ops);

CREATE TABLE IF NOT EXISTS knowledge.proposals
(
    id                  TEXT PRIMARY KEY,
    kb_id               TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    patch_mode          TEXT        NOT NULL,
    target_document_id  TEXT REFERENCES knowledge.documents (id) ON DELETE CASCADE,
    target_path         TEXT        NOT NULL,
    base_version        INTEGER,
    heading_path        TEXT,
    old_text            TEXT,
    new_text            TEXT        NOT NULL,
    doc_type            TEXT        NOT NULL DEFAULT 'Note',
    title               TEXT,
    reason              TEXT        NOT NULL,
    evidence_ref        TEXT,
    stale_after         DATE,
    status              TEXT        NOT NULL DEFAULT 'PENDING',
    proposed_by_user_id TEXT        NOT NULL,
    session_id          TEXT,
    reviewed_by         TEXT,
    reviewed_at         TIMESTAMPTZ,
    review_note         TEXT,
    created_at          TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS ix_kb_proposals_kb_status
    ON knowledge.proposals (kb_id, status, created_at DESC);

CREATE TABLE IF NOT EXISTS knowledge.search_logs
(
    id           TEXT PRIMARY KEY,
    kb_id        TEXT        NOT NULL REFERENCES knowledge.knowledge_bases (id) ON DELETE CASCADE,
    source       TEXT        NOT NULL DEFAULT 'server_chat',
    user_id      TEXT,
    agent_id     TEXT,
    session_id   TEXT,
    query        TEXT        NOT NULL,
    parsed_terms TEXT        NOT NULL,
    hit_count    INTEGER     NOT NULL,
    top_doc_ids  TEXT,
    latency_ms   INTEGER     NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL
);

CREATE INDEX IF NOT EXISTS ix_kb_search_logs_time
    ON knowledge.search_logs (created_at);

CREATE INDEX IF NOT EXISTS ix_kb_search_logs_kb_time
    ON knowledge.search_logs (kb_id, created_at DESC);

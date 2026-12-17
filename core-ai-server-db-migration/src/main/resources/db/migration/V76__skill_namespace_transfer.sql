CREATE TABLE IF NOT EXISTS app.skill_namespaces
(
    name        TEXT        PRIMARY KEY,
    description TEXT,
    created_by  TEXT        NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS uidx_skills_qualified_name
    ON app.skills ((data ->> 'qualifiedName'))
    WHERE (data ->> 'qualifiedName') IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_skills_source_type_camel
    ON app.skills ((data ->> 'sourceType'));

CREATE TABLE IF NOT EXISTS app.skill_qualified_name_aliases
(
    qualified_name TEXT        PRIMARY KEY,
    skill_id       TEXT        NOT NULL REFERENCES app.skills (id) ON DELETE CASCADE,
    namespace      TEXT        NOT NULL,
    name           TEXT        NOT NULL,
    created_by     TEXT        NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_skill_aliases_skill_id
    ON app.skill_qualified_name_aliases (skill_id);

CREATE TABLE IF NOT EXISTS app.skill_namespace_transfers
(
    id                  TEXT        PRIMARY KEY,
    skill_id            TEXT        NOT NULL,
    from_namespace      TEXT        NOT NULL,
    to_namespace        TEXT        NOT NULL,
    from_qualified_name TEXT        NOT NULL,
    to_qualified_name   TEXT        NOT NULL,
    from_user_id        TEXT        NOT NULL,
    actor_user_id       TEXT        NOT NULL,
    reason              TEXT,
    alias_created       BOOLEAN     NOT NULL DEFAULT true,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_skill_transfers_skill_id
    ON app.skill_namespace_transfers (skill_id, created_at DESC);

UPDATE app.skills
SET data = jsonb_set(data, '{updatedBy}', data -> 'userId')
WHERE (data ->> 'updatedBy') IS NULL
  AND data -> 'userId' IS NOT NULL;

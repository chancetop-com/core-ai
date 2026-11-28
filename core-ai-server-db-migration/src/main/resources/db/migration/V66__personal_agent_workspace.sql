-- Personal agents opt into the persistent workspace by default: the shared default assistant template and
-- every per-user fork get workspace_enabled=true. A value that already exists (including an explicit false,
-- which is a deliberate opt-out) is preserved. Only the default assistant forks today; the forkable template
-- set is DEFAULT_ASSISTANT_TEMPLATE_ID (PersonalAssistantService).

UPDATE app.agents
SET data = jsonb_set(
        data,
        '{sandboxConfig}',
        COALESCE(NULLIF(data -> 'sandboxConfig', 'null'::jsonb), '{}'::jsonb) || '{"workspaceEnabled": true}'::jsonb)
WHERE (id = 'default-assistant' OR forked_from = 'default-assistant')
  AND data -> 'sandboxConfig' -> 'workspaceEnabled' IS NULL;

UPDATE app.agents
SET data = jsonb_set(
        data,
        '{publishedConfig,sandboxConfig}',
        COALESCE(NULLIF(data -> 'publishedConfig' -> 'sandboxConfig', 'null'::jsonb), '{}'::jsonb) || '{"workspaceEnabled": true}'::jsonb)
WHERE (id = 'default-assistant' OR forked_from = 'default-assistant')
  AND jsonb_typeof(data -> 'publishedConfig') = 'object'
  AND data -> 'publishedConfig' -> 'sandboxConfig' -> 'workspaceEnabled' IS NULL;

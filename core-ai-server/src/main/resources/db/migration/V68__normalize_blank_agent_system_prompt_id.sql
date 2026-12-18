-- Legacy agent updates and publish snapshots could persist a blank string ("") for systemPromptId,
-- causing session creation to call SystemPromptService.resolveContent("") and fail with HTTP 500
-- even when an inline systemPrompt is present. Remove blank systemPromptId keys from app.agents.data
-- and data.publishedConfig while leaving non-blank ids untouched.

UPDATE app.agents
SET data = data #- '{systemPromptId}'
WHERE jsonb_typeof(data -> 'systemPromptId') = 'string'
  AND btrim(data ->> 'systemPromptId', E' \t\n\r') = '';

UPDATE app.agents
SET data = data #- '{publishedConfig,systemPromptId}'
WHERE jsonb_typeof(data -> 'publishedConfig') = 'object'
  AND jsonb_typeof(data -> 'publishedConfig' -> 'systemPromptId') = 'string'
  AND btrim(data -> 'publishedConfig' ->> 'systemPromptId', E' \t\n\r') = '';

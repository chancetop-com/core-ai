# agent.properties Reference

Complete reference for all configurable properties in `agent.properties`.

## File Locations

| Scope | Path |
|-------|------|
| Global | `~/.core-ai/agent.properties` |
| Workspace override | `<workspace>/.core-ai/agent.properties` |

Workspace values override global values. If a property is set in both files, the workspace value wins.

## Core Properties

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `agent.max.turn` | int | `100` | Maximum turns per agent run |
| `active.provider` | String | auto-detected | Active LLM provider key (e.g. `litellm`, `openrouter`, `openai`, `deepseek`, `azure`) |
| `core.appName` | String | `core-ai-cli` | Application name |
| `username` | String | — | Username for the agent |

## Feature Gates

| Property | Interactive / Headless | ACP | Description |
|----------|-----------------------|-----|-------------|
| `agent.memory.enabled` | `true` | `true` | Enable memory system |
| `agent.memory.daily.logs.enabled` | `false` | `false` | Enable daily logs (session-close extraction) |
| `agent.memory.prompt.extraction` | `false` | n/a | Enable prompt-level extraction triggers |
| `agent.coding.enabled` | `false` | `false` | Enable coding mode (CLI clients only; the desktop app always runs as a general assistant) |
| `agent.todo.v2.enabled` | `false` | n/a | Enable todo v2 feature |

## Tool Access

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `agent.tools.disabled` | CSV | — | Tools hidden from the agent, e.g. `web_search,web_fetch` |
| `agent.sdk.broker.enabled` | boolean | `false` | Desktop app-server: start the loopback SDK broker and inject `CORE_AI_HUB` into shell/Python processes; currently exposes the session's local tools, skill capability filtering is still being wired |

Disabled tools are filtered out when the registry materializes: they are neither advertised
to the model nor dispatchable, and sub-agents inherit the same restriction. Builtin tool-set ids
can disable a whole group (`builtin-web` expands to `web_search,web_fetch`; see
`ToolProvider.BUILTIN_*` for the full list). The setting only hides these tools — other tools
that can reach the network (e.g. `shell_command`) are unaffected.

To run the CLI without web access:

```properties
agent.tools.disabled=web_search,web_fetch
```

## Memory Properties

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `agent.memory.enabled` | boolean | `true` | Master switch for memory system |
| `agent.memory.daily.logs.enabled` | boolean | `false` | Enable daily logs — when false, memory switches to direct wiki-only extraction |
| `agent.memory.prompt.extraction` | boolean | `false` | Enable incremental extraction after each prompt |
| `agent.memory.timezone` | string | system default | Timezone for memory timestamps (e.g. `Asia/Shanghai`, `America/New_York`) |

### Memory Mode Interaction

When `agent.memory.enabled=true` and `agent.memory.daily.logs.enabled=true`:
- Session close creates daily-logs → episodes → knowledge wiki pages (full 4-layer pipeline)

When `agent.memory.enabled=true` and `agent.memory.daily.logs.enabled=false`:
- Direct mode: knowledge extracted directly to wiki pages, no daily-logs/episodes

When `agent.memory.enabled=false`:
- Memory system is completely off

## Context Compression

Compression summarizes older turns once the conversation approaches the model's context window. The window comes from the built-in model registry; unknown models (local or proxied) fall back to `128000` tokens, which is what `agent.compression.context.window` is for.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `agent.compression.enabled` | boolean | `true` | Master switch for automatic compression |
| `agent.compression.threshold` | double | `0.8` | Fraction of the context window that triggers compression |
| `agent.compression.keep.recent.turns` | int | `5` | Recent turns always kept |
| `agent.compression.keep.tokens` | int | `15000` | Minimum tokens kept after compression |
| `agent.compression.context.window` | int | model window | Override the context window used for trigger and tool-result budgeting |
| `agent.compression.summary.model` | String | main model | Model used for the summarization call (a cheaper model lowers compression cost) |

Summarization shares the main model by default, and its token usage is counted into the session (`/stats`) like any other call.

## Inline Image Budget

Chat completions are stateless, so inline images stay in the history and are resent on every LLM call. The request budget keeps the live user attachment set whole — the latest user message or the one immediately after it, so a message that carried several images is never split by the count budget — then older attachment sets newest-first, then tool images (screenshots, rendered files) one by one. An image that does not fit is replaced by a text placeholder that names the source path or the attachment label, so the agent can read or attach it again.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `agent.inline.image.max.count` | int | `16` | Inline images kept per request. `0` drops every inline image (text-only requests); `-1` disables the count limit. The live attachment set is exempt, so a message with more images than this keeps all of them; older sets are kept or dropped whole. |
| `agent.inline.image.max.bytes` | long | `4MB` for the LiteLLM proxy, `12MB` for a direct provider | Decoded byte budget per request. Accepts a byte count or a `KB`/`MB`/`GB` suffix (e.g. `4194304`, `4MB`, `2m`); `-1` disables the byte limit. |

The 4MB default fits the CLI proxy's 10MB request-body limit; a direct provider keeps the core 12MB default. Raise the byte budget only if the upstream accepts the larger request.

## LLM Provider Configuration

Providers are auto-detected when their `<provider>.api.key` is set. For `litellm`, `openai`, and `azure`, `<provider>.api.base` is also required.

If no `litellm.api.base` is configured and you are logged in to a core-ai-server (`~/.core-ai/auth.json`), the CLI injects `litellm.api.base=<server>/api/cli/v1` and `litellm.api.key=<your api key>` at startup, so a login alone is enough to run the agent.

### TLS Certificate Verification

Every HTTPS connection verifies the server certificate. A self-signed endpoint needs an explicit opt-out, which applies to that host only.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `tls.insecure.hosts` | String | — | Comma-separated host names (no scheme or port) whose certificate is accepted without verification. `*` matches any characters, e.g. `llm.internal,*.corp`. Only read from the global `agent.properties`; a workspace file cannot set it. The environment variable `TLS_INSECURE_HOSTS` adds to it. Applies to every command: sign-in, `mcp`/`agent`/`skill` commands, models, media and traces. |

A server you signed in to with `--insecure`, or whose certificate you accepted when `--login` asked, is covered already and does not need an entry.

### Base (Shared) Properties

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `llm.model` | String | — | Default model name |
| `llm.temperature` | double | `0.7` | Default temperature |
| `llm.embeddings.model` | String | `text-embedding-3-large` | Embedding model |
| `llm.request.extra_body` | JSON | — | Extra body for API requests |
| `llm.timeout.seconds` | long | `300` | Request timeout |
| `llm.connect.timeout.seconds` | long | `3` | Connection timeout |
| `llm.stream.buffer.size` | int | `0` | Stream buffer size |

### Provider-Specific Properties

Replace `<provider>` with: `litellm`, `openrouter`, `openai`, `deepseek`, `azure`

| Property | Type | Required | Description |
|----------|------|----------|-------------|
| `<provider>.api.base` | String | Yes (litellm, openai, azure) | API base URL |
| `<provider>.api.key` | String | Yes (all) | API key |
| `<provider>.model` | String | No | Model override |
| `<provider>.model.multimodal` | String | No | Multimodal model override |
| `<provider>.temperature` | double | No | Temperature override |
| `<provider>.embeddings.model` | String | No | Embedding model override |
| `<provider>.request.extra_body` | JSON | No | Extra body override |
| `<provider>.request.extra_body.<model>` | JSON | No | Extra body applied only when `<model>` is the active model |
| `<provider>.timeout.seconds` | long | No | Timeout override |
| `<provider>.connect.timeout.seconds` | long | No | Connect timeout override |
| `<provider>.stream.buffer.size` | int | No | Stream buffer override |
| `<provider>.models` | CSV | No | Comma-separated model names for `/model` picker |

Hardcoded base URLs:
- `openrouter`: `https://openrouter.ai/api/v1`
- `deepseek`: `https://api.deepseek.com/v1`

## Sub-Agent Configuration

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `agent.sub.<name>.model` | String | — | Model for sub-agent `<name>` |
| `agent.sub.<name>.provider` | String | — | LLM provider for sub-agent `<name>` |
| `agent.sub.<name>.max-turn` | int | — | Max turns for sub-agent `<name>` |

Sub-agents are auto-discovered from any property starting with `agent.sub.`. The `.<name>.` segment identifies the sub-agent. Custom agent profiles can also be defined as markdown files in `.core-ai/agents/` (see [cli-modes.md](cli-modes.md)).

## MCP Configuration

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `mcp.servers.json` | JSON | — | Local MCP server configurations (see [mcp.md](mcp.md)). Server-side MCP tools are not configured here; use `core-ai-cli mcp …` (see [hub.md](hub.md)) |

## Media Generation

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `media.image.model` | String | — | Default image generation model |
| `media.image.edit.model` | String | — | Default image-to-image model; when unset, the gateway catalog's first `image.edits` model is used |
| `media.video.model` | String | — | Default video generation model |
| `media.gateway.api.base` / `media.gateway.api.key` | String | derived from the login | Internal: `{server}/api/gateway/v1`. Written in memory by the login fallback, never to this file; do not set it by hand |
| `media.api.base` / `media.api.key` | String | falls back to `litellm.api.base` / `litellm.api.key` | Shared media endpoint |
| `media.image.api.base` / `media.image.api.key` | String | falls back to `media.*`, then the gateway | Image endpoint override; an explicit custom endpoint wins over the gateway |
| `media.video.api.base` / `media.video.api.key` | String | falls back to `media.*`, then the gateway | Video endpoint override; an explicit custom endpoint wins over the gateway |
| `media.protocol` / `media.video.protocol` | String | — | Set `VERTEX_GEMINI_INTERACTIONS` to use Vertex for video (bypasses the gateway) |
| `media.vertex.api.base`, `media.vertex.project-id`, `media.vertex.location` | String | location `global` | Vertex settings (with a Google service-account JSON) |

After `core-ai-cli --login`, image and video calls go to the server media gateway automatically; the enabled models are read from `GET /api/hub/media-models`. The tool descriptions then list those model ids and their model-specific parameters. A custom `media.*` endpoint keeps the previous generic LiteLLM behavior (no `media_id` editing, and reference images are refused rather than silently dropped).

## A2A Remote Agent Configuration

Lets the local agent delegate to agents on a core-ai-server over A2A (`search_remote_agents` / `delegate_to_remote_agent` tools). Superseded by `core-ai-cli agent run` (see [hub.md](hub.md)) — prefer the hub subcommand, which needs no per-agent configuration; these properties only remain for existing setups until the A2A client is removed.

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `a2a.autoDiscover` | boolean | `false` | Discover agents from the logged-in server at startup |

### Individual Remote Agents

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `a2a.remoteAgents` | CSV | — | Comma-separated agent IDs |
| `a2a.remoteAgents.<id>.enabled` | boolean | `true` | Enable agent |
| `a2a.remoteAgents.<id>.url` | String | required | Agent server URL |
| `a2a.remoteAgents.<id>.agentId` | String | — | Agent identifier |
| `a2a.remoteAgents.<id>.apiKey` | String | — | API key |
| `a2a.remoteAgents.<id>.apiKeyEnv` | String | — | Env var for API key |
| `a2a.remoteAgents.<id>.name` | String | auto | Tool name (alphanumeric + underscores, max 64) |
| `a2a.remoteAgents.<id>.displayName` | String | auto | Display name |
| `a2a.remoteAgents.<id>.description` | String | auto | Tool description |
| `a2a.remoteAgents.<id>.discoverable` | boolean | `false` | Agent discoverable |
| `a2a.remoteAgents.<id>.timeout` | String | `60s` | Timeout (`ms`/`s`/`m`/`h`) |
| `a2a.remoteAgents.<id>.contextPolicy` | String | `SESSION` | `SESSION` or `GLOBAL` |
| `a2a.remoteAgents.<id>.invocationMode` | String | `STREAM_BLOCKING` | Invocation mode |
| `a2a.remoteAgents.<id>.maxInputChars` | int | system default | Max input chars |
| `a2a.remoteAgents.<id>.maxOutputChars` | int | system default | Max output chars |

### Remote Servers (Discovery)

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `a2a.remoteServers` | CSV | — | Server IDs |
| `a2a.remoteServers.<id>.url` | String | required | Server URL |
| `a2a.remoteServers.<id>.apiKey` | String | — | API key |
| `a2a.remoteServers.<id>.apiKeyEnv` | String | — | Env var for API key |
| `a2a.remoteServers.<id>.discovery.enabled` | boolean | `true` | Enable discovery |
| `a2a.remoteServers.<id>.discovery.required` | boolean | `false` | Required discovery |
| `a2a.remoteServers.<id>.toolPrefix` | String | `<id>` | Tool name prefix |
| `a2a.remoteServers.<id>.includeAgents` | CSV | all | Agent whitelist |
| `a2a.remoteServers.<id>.excludeAgents` | CSV | — | Agent blacklist |
| `a2a.remoteServers.<id>.discoverable` | boolean | `false` | Expose discovered agents as discoverable |
| `a2a.remoteServers.<id>.maxInputChars` / `.maxOutputChars` | int | system default | Size limits |
| `a2a.remoteServers.<id>.timeout` | String | `60s` | Timeout |
| `a2a.remoteServers.<id>.contextPolicy` | String | `SESSION` | Context policy |
| `a2a.remoteServers.<id>.invocationMode` | String | `STREAM_BLOCKING` | Invocation mode |

## System / Infrastructure

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `sys.redis.host` | String | — | Redis host (presence enables Redis persistence) |
| `sys.persistence.file.directory` | String | — | File persistence directory |
| `sys.milvus.uri` | String | — | Milvus vector store URI (presence enables the Milvus backend) |
| `sys.milvus.token` | String | — | Milvus auth token |
| `sys.milvus.database` | String | — | Milvus database |
| `sys.milvus.username` | String | — | Milvus username |
| `sys.milvus.password` | String | — | Milvus password |
| `sys.milvus.collection` | String | — | Default collection used when a request does not specify one |
| `sys.milvus.content.field` | String | `query` | Scalar field that `Document.content` is written to / read from |
| `sys.hnswlib.path` | String | — | HnswLib vector store path (presence enables the HnswLib backend) |

## Telemetry / Tracing

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `trace.otlp.endpoint` | String | — | OTLP endpoint (set to `"local"` for local mode) |
| `trace.service.name` | String | `core-ai` | Service name |
| `trace.service.version` | String | `1.0.0` | Service version |
| `trace.environment` | String | `production` | Deployment environment |
| `trace.otlp.public.key` | String | — | OTLP public key |
| `trace.otlp.secret.key` | String | — | OTLP secret key |

## Langfuse Prompts

| Property | Type | Default | Description |
|----------|------|---------|-------------|
| `langfuse.prompt.base.url` | String | — | Langfuse base URL |
| `langfuse.prompt.public.key` | String | — | Langfuse public key |
| `langfuse.prompt.secret.key` | String | — | Langfuse secret key |
| `langfuse.prompt.timeout.seconds` | int | — | Langfuse timeout |

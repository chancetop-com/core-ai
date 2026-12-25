# core-ai Hub: Using Server-Side Tools, Skills, and Agents from the CLI

core-ai-server is the central registry for MCP tools, skills, API tools, and agents. `core-ai-cli` exposes each registry as an argv subcommand family that any agent or script can call from a shell. The registry subcommands are **pure HTTP clients**: no LLM, no local MCP, no agent session is started. The local `tool` surface is the one exception: it runs a builtin media/multimodal tool in-process, with no agent turn. Cold start is fast and output is machine-readable with `--json`.

Pattern shared by every hub kind:

```
core-ai-cli <kind> search "<what you need>" --json      # discover (names + descriptions only)
core-ai-cli <kind> describe|show <group>/<name> --json  # inspect (schema or full content)
core-ai-cli <kind> call|run|pull <group>/<name> ...     # act
```

Never guess names. Always search, then inspect, then act.

Prerequisites: the `core-ai-cli` binary on PATH (see "Installing core-ai-cli" in SKILL.md) and a login or `CORE_AI_SERVER` + `CORE_AI_API_KEY`.

## Availability

| Kind | Subcommand | Status | Section |
|------|-----------|--------|---------|
| MCP tools | `core-ai-cli mcp …` | **Available** | MCP Hub |
| Skills | `core-ai-cli skill …` | **Available** (CLI ≥ 2.0.8) | Skill Hub |
| API tools | `core-ai-cli api-tool …` | **Available** (CLI ≥ 2.0.8) | API-Tool Hub |
| Agents | `core-ai-cli agent …` | **Available** (CLI ≥ 2.0.10) | Agent Hub |
| Desktop plugins | `core-ai-cli plugin …` | **Available** (CLI ≥ 2.0.82) | Plugin Hub |
| Knowledge spaces | `core-ai-cli knowledge …` | **Available** (`spaces`/`ls`/`grep`/`read`/`propose` CLI ≥ 2.0.105; `sync` CLI ≥ 2.0.104) | Knowledge Hub |
| Everything at once | `core-ai-cli catalog …` | **Available** (CLI ≥ 2.0.19) | Tools, agents, knowledge spaces |

If your installed CLI reports an unknown subcommand (exit code 2), it predates that hub — upgrade with `core-ai-cli upgrade`, or fall back to the Web UI.

## Shared Conventions

### Authentication

Credentials resolve in this order; the first complete pair wins:

1. Flags `--server <url>` and `--api-key <key>` (accepted by every hub subcommand)
2. Environment variables `CORE_AI_SERVER` and `CORE_AI_API_KEY`
3. `~/.core-ai/auth.json`, the active entry written by `core-ai-cli --login` or the REPL `/login`

If only `--server` is given, the key for that URL is looked up in `auth.json`. Hub commands never write to `auth.json`.

Not logged in: `core-ai-cli --login [server-url]` opens the browser flow (or accepts a pasted API key) and exits.

Self-signed server (a local deployment serving core-ng's own certificate): log in with `core-ai-cli --login <url> --insecure` (or `/login <url> --insecure` in the REPL). The opt-in is stored on that server's `auth.json` entry, so later hub commands reach it without repeating the flag, and the desktop app reads the same entry. Log in again without `--insecure` to restore verification.

### Global options (every hub subcommand)

| Option | Effect |
|--------|--------|
| `--json` | Single-line JSON on stdout; errors also go to stdout as `{"error":{"code","message","status"}}` |
| `--raw` | For `call`: print only the tool's text content (pipe-friendly) |
| `--quiet` | Suppress progress and metadata on stderr |
| `--server URL` | Override server |
| `--api-key KEY` | Override key |
| `--insecure` | Skip TLS certificate verification (self-signed local server); also implied by a login that recorded it |

Human mode prints tables to stdout and metadata (duration, warnings, saved file paths) to stderr.

### Exit codes

| Code | Meaning | What an agent should do |
|------|---------|------------------------|
| 0 | Success (`call`: tool returned without `is_error`) | Parse stdout |
| 1 | Tool reported a business error (`is_error=true`), or server 5xx / MCP connection failure | Read the message; retry only if transient |
| 2 | Usage error: bad flags, invalid JSON, `--arg` without `=`, unknown subcommand | Fix the command |
| 3 | Not authenticated (401 or no credentials) | Ask the user to run `core-ai-cli --login` |
| 4 | Permission denied (403) | Stop and tell the user; do not retry |
| 5 | Server, tool, skill, or agent not found (404) | Re-run `search`; the name may be wrong or not visible to you |
| 6 | Timeout (client-side or server 504); for `agent run`, the wait limit was hit and the task is still running | Raise `--timeout`, split the work, or poll with `agent status` |
| 7 | `agent run` only: the agent needs input | Inspect `input_request` and answer with `agent reply` |

### Naming

Everything is addressed as `{group}/{name}`: `{server}/{tool}` for MCP tools, `{namespace}/{skill}` for skills. Responses also carry a stable identifier (`ref_id` for tools, `id` for skills); prefer it in stored configuration because display names can be renamed.

### Search results

Search returns two levels: the groups that matched (with a match count) and a diversified list of items, at most 3 per group by default. When a group shows `(+N more, --on-server X)` (or the equivalent `--namespace` for skills), drill in with that flag to see the rest.

## MCP Hub (`core-ai-cli mcp`)

Search and execute MCP tools registered on core-ai-server. Requires the `mcp.call` permission; by default only admins have it until an admin grants it to the `user` role.

| Command | Purpose |
|---------|---------|
| `core-ai-cli mcp servers` | List MCP servers visible to you: name, description, category, connection state, tool count, `stale` flag |
| `core-ai-cli mcp search [query] [--on-server S] [--limit N]` | Search the tool catalog. Omit query to list everything. `--limit` default 20, max 200 |
| `core-ai-cli mcp describe <server>/<tool>` | One tool's description and `input_schema`. Read this before calling |
| `core-ai-cli mcp call <server>/<tool> [args…]` | Execute the tool on the server |
| `core-ai-cli mcp status [server]` | Connection state and tool counts (detailed form of `servers`) |
| `core-ai-cli mcp instructions [--format md\|claude\|codex]` | Print a paste-ready snippet for CLAUDE.md / AGENTS.md |

### Passing arguments to `call`

| Option | Use |
|--------|-----|
| `--args '<json object>'` | Whole argument object as JSON |
| `--args-file <path>` | Read the JSON object from a file; `-` reads stdin |
| `--arg key=value` (repeatable) | Single argument. Values are coerced to `integer`/`number`/`boolean`/`array`/`object` using the tool's `input_schema`; unparseable values stay strings with a warning |
| `--timeout <sec>` | Server-side wait limit, default 60, max 300 |
| `--out-dir <dir>` | Where image content is saved (default: current directory); the path is printed on stderr |
| `--max-output <n>` | Truncate printed text after n chars (default 65536); a truncation notice is appended |

Sources merge in the order `--args`, then `--args-file`, then `--arg` overrides.

### Call response (`--json`)

```json
{"call_id":"…","success":true,"is_error":false,
 "content":[{"type":"text","text":"…"}],
 "text":"…","duration_ms":812,"server_state":"CONNECTED"}
```

`is_error=true` means the MCP tool itself reported a failure (HTTP 200, exit 1). Transport or connection failures come back as HTTP 502 with `server_state` (exit 1). Image parts are written to disk, not printed.

### Examples

```bash
core-ai-cli mcp search "jira issue" --json
core-ai-cli mcp describe jira/create_issue --json
core-ai-cli mcp call jira/create_issue --arg project=CORE --arg summary="SSE timeout" --raw
echo '{"project":"CORE","summary":"x"}' | core-ai-cli mcp call jira/create_issue --args-file - --json
core-ai-cli mcp search google --on-server google-gbp      # drill into one server, no per-server cap
```

### Relationship to local MCP

`core-ai-cli mcp …` talks to servers registered on core-ai-server. It does not see the local MCP servers configured in `mcp.servers.json` / `<workspace>/.core-ai/MCP.json`; those belong only to the local agent (see [mcp.md](mcp.md)). Credentials for hub servers live on the server; the CLI holds only your API key.

## Skill Hub (`core-ai-cli skill`)

Server-side skills (`SKILL.md` + resources, the same format Claude Code and Codex use) become discoverable and installable from the shell. Permission: `skill.view` (the default `user` role has it); `push` needs `skill.manage`.

| Command | Purpose |
|---------|---------|
| `skill search <query> [--namespace NS] [--source upload\|repo] [--limit N]` | Search by name, namespace, description, allowed-tools |
| `skill show <ns>/<name> [--raw]` | Metadata + SKILL.md body. `--raw` prints only the body: feed it straight into your context and follow it, no install needed |
| `skill pull <ns>/<name> [--workspace \| --to DIR] [--force]` | Install. Default `~/.core-ai/skills/<ns>/<name>/`; `--workspace` writes `<workspace>/.core-ai/skills/`; `--to .claude/skills` targets Claude Code |
| `skill list [--workspace]` | Local skills with state: `up-to-date`, `outdated`, `modified`, `local` |
| `skill update [<ns>/<name>… \| --all]` | Re-pull outdated skills; skips locally modified ones unless `--force` |
| `skill remove <ns>/<name>` | Delete a local copy |
| `skill push <dir> [--namespace NS]` | Upload a local skill directory to the server; a successful push links the directory (see below) |
| `skill instructions` | Paste-ready snippet |

A bare name without `/` is accepted when it is unique on the server; if ambiguous the CLI exits 2 and lists candidates. Hub-linked directories carry a `.skill-hub.json` marker (id, digest, server) so `list`/`update` can detect server-side changes — `pull` writes it, and `push` writes it into the pushed directory too. `pull`/`update` resolve to the linked directory instead of creating a second copy, so pushing your own skill and pulling it back leaves one working copy, not two.

Inside the REPL, `/skill` still opens the interactive menu for the same operations, and `/skill <name>` loads a local skill into the conversation.

## Plugin Hub (`core-ai-cli plugin`)

The server's desktop plugin registry (`/api/plugins`) pins plugin packages — a manifest, a version, a `download_url` and a sha256. The registry never hosts the bytes; `plugin install` downloads the pinned URL, verifies the digest and extracts the zip into the same `~/.core-ai/plugins/<id>/` roots the local `/plugins` command uses. The desktop app keeps its own content-addressed store and installs a registry package through its Plugins page or Hub panel. Permission: `plugin.view` (the default `user` role has it); `publish` needs `plugin.manage` (admin by default). Local `list`/`remove` need no server permission.

| Command | Purpose |
|---------|---------|
| `plugin search [query] [--offset N] [--limit N]` | Search the registry by id, name, vendor or description |
| `plugin show <id> [--raw]` | Identity, digest, capabilities and the full manifest. `--raw` prints only the manifest |
| `plugin install <id> [--workspace] [--force]` | Download, verify sha256 and install. Default `~/.core-ai/plugins/<id>/`; `--workspace` writes `<workspace>/.core-ai/plugins/<id>/`; `--force` replaces an existing copy |
| `plugin list [--workspace]` | Locally installed packages from both roots (or only the workspace root) |
| `plugin remove <id\|name> [--workspace]` | Delete a local package by id or manifest name |
| `plugin publish <zip> --download-url <url> [--vendor V] [--homepage U]` | Read `plugin.json` from the zip, compute sha256/size, and register (or update) the entry. The URL must serve those exact bytes |
| `plugin delete <id>` | Delete the registry entry (the package file at the download URL is untouched); needs `plugin.manage` |

`install` emits `{"id","version","status","installed_to","files"}` in `--json` mode; `publish` returns the registry entry view. A digest or size mismatch is a hard failure — nothing is extracted. The package layout is the desktop layout: `plugin.json` (or legacy `.claude-plugin/plugin.json`) at the archive root.

Publishing a package from CI usually means attaching the zip to a GitHub release and running:

```bash
core-ai-cli plugin publish ./dist/acme-plugin.zip \
  --download-url https://github.com/acme/plugin/releases/download/v1.0.0/acme-plugin.zip \
  --json
```

## API-Tool Hub (`core-ai-cli api-tool`)

API tools are internal Service APIs imported into the server from core-ng applications (the same ones exposed at `/api/api-tools/mcp`). One app contains services, each with operations; the operation is the callable unit. Permission: `apitool.call`.

| Command | Purpose |
|---------|---------|
| `api-tool apps` | Visible apps with service and operation counts |
| `api-tool search <query> [--on-app APP] [--service SVC] [--limit N]` | Search operations by app, service, operation name, description, HTTP method, path |
| `api-tool describe <app>/<service>/<operation>` | Method, path, `input_schema`, `output_schema`, example. Also accepts the function form `app_service_operation` |
| `api-tool call <app>/<service>/<operation> [--args JSON \| --args-file F \| --arg k=v …] [--timeout SEC] [--max-output N]` | Execute; same argument flags as `mcp call`. Response adds `status_code`; a backend 4xx/5xx is `is_error=true` with exit 1 |
| `api-tool instructions` | Paste-ready snippet |

Names have three segments (`{app}/{service}/{operation}`). Calls carry your identity to the backend as caller headers, so data-scoping is enforced there.

## Agent Hub (`core-ai-cli agent`)

Run published server-side agents as delegates, replacing the older `delegate_to_remote_agent` A2A path. Only agents that are published (or your own drafts, plus the system default) are visible; the catalog exposes capability summaries, never system prompts or tool lists. Permission: `chat.use`.

| Command | Purpose |
|---------|---------|
| `agent search [query] [--type agent\|llm_call] [--source server\|external] [--limit N]` | Visible agents: id, name, type, description, skills, sub agents |
| `agent show <id \| name>` | Capability summary (id, type, status, source, skills, sub agents, input hint) |
| `agent run <id \| name> --task "…"` | Execute and wait. Options: `--task-file F\|-`, `--context-id ID`, `--attach URL` and `--attach-file PATH` (both repeatable), `--timeout SEC` (default 120, max 300), `--detach`, `--max-output N`, `--json` |
| `agent status <task_id>` | Poll a run that returned `running` (cheap; no new turn) |
| `agent reply <task_id> --approve \| --deny \| --message "…"` | Answer an `input_required` run (tool approval or missing information); resumes the same conversation |
| `agent cancel <task_id>` | Cancel a run |
| `agent instructions [--format md\|claude\|codex]` | Paste-ready snippet |

Result shape (`--json`): `{task_id, context_id, status, output, input_request?, token_usage, duration_ms}`, status ∈ `completed | failed | cancelled | input_required | running`.

Status and exit codes: `completed` → 0, `failed`/`cancelled` → 1, `running` (wait limit hit, task continues) → 6, **`input_required` → 7**. Exit 7 is not a failure: read `input_request`, then `agent reply`. Reuse `context_id` on a later `run` to continue the same conversation. Keep `--task` self-contained; the agent cannot see your local files: pass `--attach <URL>` for a URL it fetches itself, or `--attach-file <path>` to upload a local file first (images and PDFs then reach the agent like chat attachments). A bare name is accepted when unique among visible agents; otherwise the CLI exits 2 and lists candidate ids.

```bash
core-ai-cli agent search "code review" --json
core-ai-cli agent run code-reviewer --task "review https://github.com/org/repo/pull/12" --json
core-ai-cli agent run <agent-id> --task-file - --context-id <context_id> < spec.md   # continue a conversation
core-ai-cli agent reply <task_id> --approve --json
```

## Model Hub (`core-ai-cli model`)

One-shot, stateless LLM calls where the **client defines every message** — no agent or LLM_CALL definition has to exist on the server. Calls go through the gateway's OpenAI-compatible `POST /api/gateway/v1/chat/completions`, so model routing, failover, quota and audit apply as for any gateway caller.

| Command | Purpose |
|---------|---------|
| `model list` | Chat models you can call: id, provider, context window, accepted inputs (image / pdf / video), reasoning-effort levels |
| `model call -m <model> …` | Call the model once and print the answer |

`model call` options:

| Option | Meaning |
|--------|---------|
| `--system TEXT`, `--system-file F\|-` | System prompt (joined when both are given) |
| `--messages-file F\|-` | OpenAI-style message history: a JSON array, or `{"messages": [...]}`; sent after the system prompt |
| `-u, --user TEXT`, `--user-file F\|-` | The trailing user message (joined when both are given) |
| `--attach-file PATH` (repeatable) | Added to the `--user` message: images and PDFs are inlined as base64 data URLs, UTF-8 text files as text parts (20 MB per file) |
| `--image-url URL` (repeatable) | Image URL (or data URL) added to the `--user` message |
| `--temperature N`, `--max-tokens N`, `--reasoning-effort LEVEL` | Sampling controls (`--max-tokens` is sent as `max_completion_tokens`) |
| `--response-schema JSON\|PATH` | Structured output: a JSON object schema, inline or from a file. Sent as `response_format: json_schema`, named after the schema `title` (or `--schema-name`), non-strict unless `--strict` |
| `--json-object` | Ask for any JSON object (`response_format: json_object`) |
| `--timeout SEC` | Wait for the model (default 300, max 600) |

Only one of `--system-file`, `--user-file`, `--messages-file` can read stdin.

Result shape (`--json`): `{model, content, output?, output_error?, finish_reason, token_usage: {input, output}}`. `output` (the parsed JSON value) is present only with `--response-schema` / `--json-object`. Human mode prints the answer (or the pretty-printed structured output) on stdout and usage on stderr. Exit codes: 0 success; 1 when structured output was requested but the model did not return valid JSON (`output_error` explains), or the gateway failed.

```bash
core-ai-cli model list
core-ai-cli model call -m gpt-4.1 --system "You are a translator" --user "translate to English: 你好" --json
core-ai-cli model call -m gpt-4.1 --user "extract the invoice fields" --attach-file invoice.pdf \
    --response-schema '{"title":"invoice","type":"object","properties":{"total":{"type":"number"}},"required":["total"]}' --json
cat history.json | core-ai-cli model call -m gpt-4.1 --messages-file - --user "and now summarise" --json
```

## Catalog (`core-ai-cli catalog`)

The whole catalog in **one request**: every MCP tool, Service API operation, agent / LLM_CALL
definition and knowledge space the account can call or read, from `GET /api/hub/catalog`. It exists
because enumerating a large account through the per-kind commands costs one listing per MCP server
and per API app — dozens of requests and, locally, a process start each. The `core_ai_session` SDK's
local transport builds its catalog from this command.

| Command | Purpose |
|---------|---------|
| `core-ai-cli catalog [--kind mcp\|api\|agent\|llm_call\|knowledge] [--json]` | One response with `sections`, `sources` and `tools` |

- `sections` names the kinds the response covers; a kind missing from it is one these credentials may
  not read (the read surfaces keep their own permissions: `mcp.call`, `apitool.call`, `chat.use`,
  `knowledge.view`) — a gap to report, not an empty result to mistake for "nothing there".
- `sources` carries the MCP servers and API apps behind the tools, including a `stale` flag for a
  source the server could not refresh.
- Each tool is `{kind, name, path, group, ref_id, description, stale}`; `path` is what every other
  command addresses (`server/tool`, `app/service/operation`, the bare name for agents, or the space
  name for a `knowledge` entry).
- A `knowledge` entry is a knowledge space, not a callable tool: `ref_id` is the space id, `group` is
  its visibility (`PUBLIC` / `PRIVATE`), and the space is read with `core-ai-cli knowledge` (see
  Knowledge Hub below). Like `core-ai-cli knowledge spaces`, it only lists spaces with
  `allow_cli_access` enabled when the caller authenticates with an API key or CLI login.
- Human mode prints the counts and the sources; `--json` prints the whole response — the tools
  themselves are the machine contract.

```bash
core-ai-cli catalog --json | jq '{tools: (.tools | length), kinds: (.tools | group_by(.kind) | map({kind: .[0].kind, n: length}))}'
core-ai-cli catalog --kind agent --json
core-ai-cli catalog --kind knowledge --json
```

## Knowledge Hub (`core-ai-cli knowledge`)

Knowledge spaces hold the company's business processes, rules and reference documents. The CLI reads
and searches them through the same `/api/knowledge/*` REST surface as the web console. Only spaces
with `allow_cli_access` enabled are visible to CLI credentials, and the caller must be an internal
user with `knowledge.view`.

| Command | Purpose |
|---------|---------|
| `core-ai-cli knowledge spaces [--json]` | List the knowledge spaces you can reach: id, visibility, your role, description and each space's `pinned_paths` (required reading) |
| `core-ai-cli knowledge ls <space> [--prefix /dir/] [--all] [--json]` | Document index: `path`, `title`, `summary`, `doc_id` and version. Spaces over 200 documents collapse to top-level folders until you pass `--prefix` or `--all` |
| `core-ai-cli knowledge grep <space> "<keywords>" [--prefix /dir/] [--exclude-doc ID] [--limit N] [--json]` | Keyword search: AND-matched first, falling back to partial matches with an honest `hint`; each hit carries a snippet, line range and citation |
| `core-ai-cli knowledge read <space> <docId\|path> [--version N] [--start-line 1] [--max-lines 200] [--json]` | Read exact lines with line numbers, citation and resolved internal links. `EXTERNAL` mirrors come wrapped in `[EXTERNAL_UNTRUSTED_CONTENT]` |
| `core-ai-cli knowledge propose <space> --mode create\|append\|replace_section ... --reason "..." [--json]` | Submit a change proposal for a `NATIVE` document; an editor approves it in the web console |
| `core-ai-cli knowledge sync <space> <dir> [--prefix /docs/] [--source-url-base URL] [--prune] [--dry-run]` | Mirror local Markdown into a space as read-only `EXTERNAL` documents (incremental by file hash) |

`<space>` accepts the space name or its id (names are resolved among the spaces you can reach; pass
the id when ambiguous). Every command takes `--json`; errors use the shared exit codes (3 not logged
in, 4 permission denied, 5 not found).

```bash
core-ai-cli knowledge spaces --json
core-ai-cli knowledge ls "Engineering Handbook" --prefix /processes/ --json
core-ai-cli knowledge grep "Engineering Handbook" "order refund" --limit 8 --json
core-ai-cli knowledge read "Engineering Handbook" /processes/order-refund.md --start-line 1 --max-lines 200
```

## Snippet for other agents

Every hub prints the same merged snippet (`mcp | skill | api-tool | agent instructions`, `--format` only changes the heading). Current content:

```text
## Company tools & skills (core-ai Hub)  # paste into CLAUDE.md
Tools:  core-ai-cli mcp search "<what you need>" --json
        core-ai-cli mcp describe <server>/<tool> --json      # read input_schema before calling
        core-ai-cli mcp call <server>/<tool> --args '<json>' --json
Do NOT guess tool names.
API tools: core-ai-cli api-tool search "<need>" --json -> api-tool describe <app>/<svc>/<op> --json -> api-tool call <app>/<svc>/<op> --args '<json>' --json
Exit 1 with status_code >= 400 = the backend rejected the request; read "text" for the error body.
Skills: when a task matches a known workflow, first check for a skill:
  1. Discover: core-ai-cli skill search "<topic>" --json
  2. Read:     core-ai-cli skill show <namespace>/<name> --raw   # prints SKILL.md; follow its instructions
  3. Optional: core-ai-cli skill pull <namespace>/<name> --to .claude/skills   # install for reuse
Skill scripts: write them with the core_ai_session Python SDK — `from core_ai_session import session`
  picks the transport (session hub in a sandbox, this CLI on your machine), so one script runs in both places;
  never read *_TOKEN/*_KEY env vars or hand-roll HTTP clients. How-to: core-ai-cli skill show Stephen/core-ai-cli-manual
Agents: when a sub-task fits a specialist better than you, delegate:
  1. core-ai-cli agent search "<capability>" --json
  2. core-ai-cli agent run <id> --task "<self-contained task with all context>" --json
     exit 0 = done (read "output"); exit 7 = it needs input: inspect "input_request", then
     core-ai-cli agent reply <task_id> --approve|--deny|--message "..." --json;
     exit 6 = still running: core-ai-cli agent status <task_id>
  3. Continue the same conversation with --context-id <context_id>.
  Never send local files wholesale; send the excerpt the agent needs.
Knowledge: check the company knowledge spaces before answering from memory or guessing:
  1. List:   core-ai-cli knowledge spaces --json            # spaces you can reach from this CLI
  2. Index:  core-ai-cli knowledge ls <space> --json        # path + title + summary of every document
  3. Search: core-ai-cli knowledge grep <space> "<keywords>" --json   # hits with snippets and citations
  4. Read:   core-ai-cli knowledge read <space> <docId|path> --json   # exact lines; follow "links"
  Propose edits to a NATIVE document with core-ai-cli knowledge propose <space> ... (an editor approves).
Models: for a one-shot LLM call where you write the prompt yourself (no agent needed):
  core-ai-cli model list --json
  core-ai-cli model call -m <model> --system "..." --user "..." [--attach-file img.png] [--response-schema schema.json] --json
  stateless: pass prior turns with --messages-file; with a schema read "output" (exit 1 = output was not valid JSON).
Exit code 0 = success; parse stdout as JSON. On 4 (permission) stop and tell the user.
```

## Speech (`core-ai-cli speech`)

Speech-to-text is a server capability: the CLI uploads the audio clip to
`POST /api/speech/transcriptions` and prints the transcript. The server picks a model that declares
the `audio.transcriptions` gateway endpoint, or falls back to its Azure Speech credential; if neither
is configured the command fails with `speech transcription is not configured on this server`.

```bash
core-ai-cli speech models                                   # what the server can use, plus default
core-ai-cli speech transcribe meeting.m4a --language zh-CN  # text to stdout, metadata to stderr
                                                           # (omit --language: gateway models auto-detect; Azure uses zh-CN)
core-ai-cli speech transcribe interview.mp3 --output interview.txt
core-ai-cli speech transcribe interview.mp3 --format segments  # [HH:MM:SS] Speaker N: text
core-ai-cli speech transcribe clip.wav --json                  # full view: text, language, segments
```

`--format text` is the default (full text). `--format segments` prints one phrase per line with its
start time and, when the provider separates speakers (Azure Speech, `*-diarize` models), a speaker
label. `--format json` is the same as `--json`. Supported input formats are wav, mp3, m4a/mp4,
ogg/opus, webm and flac (9 MB limit, set by the server's 10 MB multipart budget). `--model` pins one
of the ids from `speech models`; omit it for the server default. When an agent needs a transcript, it
calls the `transcribe_audio` builtin (`file`, optional `language`/`model`/`prompt`, and `timestamps:true`
for `[mm:ss] Speaker N:` lines) — the same model catalog and the same endpoint.

The desktop composer uses this path from its microphone button: it records 16 kHz mono WAV locally,
the engine forwards it to the same endpoint, and the transcript is inserted into the draft.

### Synthesis

```bash
core-ai-cli speech models --synthesis                       # TTS models and the default
core-ai-cli speech synthesize "Hello" --voice alloy --output hello.mp3
core-ai-cli speech synthesize "你好" --voice-profile vp_xxx --output hi.mp3 --json
```

`--json` prints `output`, `bytes`, `contentType`, `model`, `provider`, `voice`; with `--voice-profile` it also
prints `voiceProfileId`. `--voice` and `--voice-profile` are mutually exclusive (exit 2, nothing is sent).
`--voice-profile` always routes to Azure Speech. `--speed` is not guaranteed to take effect on cloned voices.

### Voice cloning (`core-ai-cli speech voice`)

Clone a voice from a spoken consent statement plus 1–5 samples of the same person. Requires the
`speech.voice.manage` permission; reading (`list`, `show`) only needs normal chat access.

```bash
core-ai-cli speech voice consent-text --locale zh-CN --talent-name "Zhang San" --company "Acme"   # what to record
core-ai-cli speech voice create --name demo --consent consent.wav --sample s1.wav --sample s2.wav \
    --talent-name "Zhang San" --company "Acme" [--locale zh-CN] [--base-model MAI-Voice-2] [--description "..."]
core-ai-cli speech voice list [--status READY] [--all] --json
core-ai-cli speech voice show vp_xxx --json
core-ai-cli speech voice delete vp_xxx --yes [--no-wait] --json
```

- **Audio rules** (checked locally before upload, exit 2): files exist, wav or mp3 only, consent + samples
  total at most 9 MB, 1–5 `--sample` files. Samples run 5–90 seconds in total; consent and samples must be
  recorded in the same language (`--locale`). To shrink a recording:
  `ffmpeg -i input.wav -ac 1 -ar 16000 -c:a pcm_s16le sample_16k.wav` (or MP3 with `-b:a 64k`).
- **`create` waits by default**: it uploads, prints `voice profile created (id=vp_..., status=CREATING_CONSENT)`
  on stderr, then polls every 2 seconds through `CREATING_CONSENT → CREATING_VOICE → READY`.
  `--timeout-seconds` (default 300) bounds the wait; `--no-wait` returns the `202` view straight away and you
  poll with `voice show <id>`. `--json` prints the final `SpeechVoiceView` (also when it is `FAILED`).
- **`delete` never prompts**: without `--yes` it exits 2 and sends nothing, with or without `--json`. If the
  server answers `DELETING` the command polls until the voice is gone (404 counts as deleted) or the timeout
  passes; `--no-wait` prints `DELETING` and exits 0. `--json` prints `{"id","status"}`.

| Exit code | `speech voice` meaning |
|-----------|------------------------|
| 0 | `create`: READY (or accepted with `--no-wait`); `delete`: DELETED (or DELETING with `--no-wait`); reads succeeded |
| 1 | `create`: profile FAILED (`failureCode`, `failureMessage`, and `consentFailureCode` when consent verification failed), or a server/upstream error |
| 2 | Usage: missing `--yes`, bad file type, over 9 MB, wrong number of samples, `--voice` with `--voice-profile` |
| 3 / 4 / 5 | Not authenticated / permission denied (including `speech.voice.manage`) / voice profile not found |
| 6 | `--timeout-seconds` elapsed while the profile was still creating or deleting; check `speech voice show <id>` later |

Failures in `--json` mode use the shared envelope `{"error":{"code","message","status"}}`.

## Inside a core-ai sandbox (`core-ai-sandbox`)

Code running inside a server agent's sandbox (skill scripts, ad-hoc python, shell) can use **exactly what the agent has configured**: its MCP servers, API tools, LLM_CALL definitions, sub-agents, and non-sandboxed builtin tools. There is no raw LLM endpoint — a script reaches an LLM only through an LLM_CALL definition the agent author attached.

```text
script (python/bash)  ──▶  127.0.0.1:8081/hub/*  (in-pod runtime)  ──Bearer cst_…──▶  core-ai-server /api/sandbox-hub/*
                                                                                     └─ runs on the pod that owns the session
```

- **Scripts hold no credentials.** The runtime injects `CORE_AI_HUB=http://127.0.0.1:8081/hub` (plus `CORE_AI_SESSION_ID` / `CORE_AI_AGENT_NAME` for logging) and attaches the session token itself — it also replaces any `Authorization` header a script sends.
- The hub listener is **loopback-only** (`127.0.0.1:8081`), so nothing outside the pod can borrow the session identity.
- Session tokens (`cst_…`) are accepted **only** on `/api/sandbox-hub/*`; user API keys are rejected there, and a session token is rejected on every other path.
- Calls run on the pod owning the session — same session state, same quota, same traces — and are recorded in the Hub Call list with `source=sandbox`.
- When the session releases its sandbox the binding is dropped: calls fail with 401 `sandbox is no longer bound` (Python raises `NotBoundError`).

### Discover, then call

Everything is driven by the session catalog — never hardcode tool names or endpoints:

```bash
core-ai-sandbox catalog                                  # every callable tool, grouped by kind
core-ai-sandbox tools "review" --kind mcp                # search within a kind
core-ai-sandbox describe google_gbp_get_reviews          # description + input_schema
core-ai-sandbox call google_gbp_get_reviews --arg location=locations/123 --json
```

| Kind | Python | What it is |
|------|--------|-----------|
| `mcp` | `s.mcp["<server>"]["<tool>"](...)` | Tools of the session's configured MCP servers |
| `api` | `s.api["<app>"]["<service>"]["<operation>"](...)` | Service API operations; caller identity is forwarded to the backend |
| `llm_call` | `s.llm_call["<definition>"](query=..., image_url=...)` | LLM_CALL definitions — the only LLM path for a script |
| `agent` | `s.agent["<name>"].run("...")` | Sub-agent delegation; usually long-running (see tasks) |
| `builtin` | `s.tool("<tool name>")(...)` | The agent's non-sandboxed builtin tools |

Tool names come from the catalog and are unique across kinds, so `s.tool("<name>")` / `core-ai-sandbox call <name>` reach any of them. Out of a sandbox the same discovery happens through the user-level hub commands (the local `CliSession` drives them for you): `core-ai-cli mcp servers` + `mcp search --on-server`, `api-tool apps` + `api-tool search --on-app`, `agent search --type agent|llm_call`.

### Python SDK

One package for both places: `core_ai_session` is preinstalled in the sandbox image, and the same wheel is attached to each runtime release — `pip install https://github.com/chancetop-com/core-ai/releases/download/sandbox-v<runtime version>/core_ai_session-<runtime version>-py3-none-any.whl` (from a checkout: `pip install -e sdk/core-ai-session`). A skill script is therefore written once and runs either way — see "Running the same script locally" below.

```python
from core_ai_session import session, ToolError, NotBoundError, ToolNotFoundError

s = session()                       # sandbox: the session hub; local shell: core-ai-cli
s.me()                              # session_id, agent_name, tool_count, contract_version
s.catalog()                         # full catalog; s.refresh() re-reads it after tool changes
s.tools("review", kind="mcp")       # search
s.describe("google_gbp_get_reviews")

r = s.mcp["google-gbp"]["get_reviews"](location="locations/123", limit=5)
r.text                              # text content, joined
r.data                              # parsed JSON when the text is JSON, else None — the only parse entry
r.call_id, r.duration_ms, r.llm_usage
str(r)                              # == r.text

try:
    s.api["crm"]["leads"]["create"](name="Acme")
except ToolError as e:              # is_error=true and HTTP 4xx/5xx always raise
    e.message, e.status_code, e.call_id
```

- Missing required arguments are caught locally against `describe`'s `input_schema`, with no round trip.
- Long calls (async builtin tools, slow sub-agents) return a `Task` instead of a result: `t.status`, `t.poll()`, `t.wait(timeout=600)`. `s.agent["<name>"].run("...", wait=False)` returns one immediately.
- `AsyncSession` (`async_session()`) mirrors the same API with `await`, for scripts that already use `asyncio`.
- Files: `s.files.publish("/workspace/report.html", title="月报")` uploads through the session's `submit_artifacts` tool and returns a `download_url` usable as an `image_url`-style argument.
- `s.close()`; `session()` also works as a context manager.

### Running the same script locally

The script is written once: `session()` picks the transport from the environment, and the three transports share one API (namespace tree, `input_schema` pre-validation, result and error mapping, `Task` polling), so what runs here runs in the sandbox unchanged.

| Transport | Selected when | Executes as |
|-----------|---------------|-------------|
| `FakeSession` | imported explicitly from `core_ai_session.testing` | nothing — in-process fixtures; no credentials, no network |
| `CliSession` / `AsyncCliSession` | `CORE_AI_HUB` **not** set (or `session(backend="cli")`) | `core-ai-cli … --json` subprocesses, with **your** identity |
| `Session` / `AsyncSession` | `CORE_AI_HUB` set — the sandbox runtime sets it | the session hub, as the **session's** caller |

```python
# offline unit test: the fake exposes the same namespaces as production
import json
from core_ai_session.testing import FakeSession
fake = FakeSession(catalog=json.load(open("catalog.json")))   # exported from a real session (below)
fake.mcp["google-gbp"]["get_reviews"].returns({"reviews": [...]})
fake.calls                                              # assert call sequence and arguments
fake.describe("google-gbp/list_reviews").input_schema   # offline details: FakeSession(details=[...])
run_audit(session=fake)                                 # the script takes the session as a parameter

# the same script against the real tools, on this machine
run_audit()                                             # session() -> CliSession -> core-ai-cli
```

Inside this repository `FakeSession.from_fixture("catalog")` is a shortcut for the same thing: it reads
the checked-in `sdk/core-ai-session/contract-fixtures/*.json`. An installed wheel ships the package but not those
files, so use the exported-catalog form there (`from_fixture` says so if it cannot find them).

Export one real catalog per agent (`core-ai-sandbox catalog --json > catalog.json`) so the fake exposes the same namespaces as production.

A local catalog comes from `core-ai-cli catalog` (CLI ≥ 2.0.19) — one request, the same
everything-the-user-can-reach answer the server hands a sandbox session — plus `core-ai-cli tool list`
for the builtin media/multimodal tools this machine can run. An older CLI has no `catalog` subcommand
and the SDK falls back to enumerating source by source, which is correct but costs a listing per MCP
server and per API app; a CLI without `tool` simply has no local builtins (the SDK skips them, it does
not flag a gap). Either way the local catalog is best effort: a source the server could not refresh is
flagged (`catalog_gaps`), and the sandbox catalogs are authoritative.

The local builtin surface is the media/multimodal tools a media-capable agent has (plus
`transcribe_audio` when you are signed in):

```bash
core-ai-cli tool list --json                  # what this machine can run, with input_schema
core-ai-cli tool describe generate_image      # one tool's schema and effective timeout
core-ai-cli tool call generate_image --args '{"prompt":"a quiet café at dusk"}'
core-ai-cli tool call generate_video --args '{"prompt":"a slow pan"}'   # pending + task_id
core-ai-cli tool task <video_id>              # poll; get_video_status downloads the MP4
```

`generate_image` / `caption_image` / `summarize_pdf` use your own media/LLM configuration; `generate_video`
and `get_video_status` need a video provider/model; `understand_video` needs a login (it calls
`POST /api/hub/media/understand-video`) and accepts a `video_<uuid>` reference (pass `--session` when that
reference belongs to a session), a local video path, or an http(s) URL. Generated images and videos land
under `{workspace}/.core-ai/media/{images,videos}`.

`CORE_AI_HUB` always wins and there is no fallback: while it is set, `backend="cli"` is refused and a dead sandbox raises `NotBoundError` — calls never quietly re-run under your local identity. Point the SDK at another binary with `CORE_AI_CLI=/path/to/cli` (tests use this to run a fake CLI). The local backend needs `core-ai-cli` ≥ 2.0.10 (`api-tool` and `agent` subcommands); the `tool` subcommand ships with the local builtin surface, and an older CLI simply leaves the `builtin` namespace empty. If a command is rejected, the error names the installed version and the required one.

#### Checking the local transport

- `python -m unittest discover -s sdk/core-ai-session/tests` — the whole SDK suite, offline and credential-free: every transport is replayed against the same `sdk/core-ai-session/contract-fixtures/*.json` that the Go runtime and the server assert against. CI runs it, plus the Go tests, on every change under `core-ai-sandbox-runtime/` (`.github/workflows/sandbox-check.yml`).
- `python sdk/core-ai-session/tests/verify_live_cli.py [--tool <name> [--call --arg k=v]] [--dump DIR]` — the same code against your **installed** `core-ai-cli`, printing `me`, the catalog, one `describe`, and optionally one real call, so a drifted envelope is visible at once. Read-only unless `--call` is passed.

#### What stays different locally

The script API is unified; the identity and the reach are not, deliberately and loudly:

| | In a sandbox | Locally |
|---|---|---|
| Catalog means | what the **agent mounts** | what **you can see** (`mcp servers`, `api-tool apps`, visible agents), enumerated best effort — see `session.catalog_gaps` |
| `s.me()` | session id, agent name, `contract_version` | `sandbox_state="local"`, no session; one warning is logged |
| Identity | the session's caller; backend data scoping applies | you — caller headers, permissions and data scoping are yours |
| `llm_call` / `agent` | everything the agent mounts | only what you can run yourself |
| `mcp.call` permission | comes with the agent's mount | admin-only until granted to your role, so a local 403 is not a production 403 |
| `builtin` tools | `web_search`, `submit_artifacts`, `files.publish` plus the agent's media/multimodal tools | the media/multimodal tools from `core-ai-cli tool list` (`generate_image`, `generate_video`, `get_video_status`, `caption_image`, `understand_video`, `summarize_pdf`, and `transcribe_audio` when signed in); session/UI builtins (`submit_artifacts`, `web_search`, …) are absent and raise `ToolNotFoundError`, never a fake success |
| Call timeout | up to 600 s | mcp/api/agent: capped at 300 s by `--timeout` (the SDK clamps with one warning, returns a `Task`, and the work keeps running); builtins use the tool's own timeout (up to 1800 s) |
| Quota and traces | the session's | yours |
| Windows argv limits | n/a (Linux pod) | names, JSON arguments and task text travel on **stdin** (`--args-file -`, `--task-file -`); nothing long ever goes into argv |
| Lifetime | tied to the session binding: releasing the sandbox ⇒ `NotBoundError` | one subprocess per call — nothing to bind, nothing to release |

A run that waits for input behaves the same in both places (`status="pending"`, keep polling), except that locally there is no chat caller to answer it: the SDK logs once how to unblock it with `core-ai-cli agent reply <task_id> --approve|--deny|--message "…"`.

### Limits

- A sandbox cannot change its own capability set: no loading tools or skills, no creating LLM_CALL definitions, no user-level hub access. The local backend is equally read-only — it can only call what your own account already reaches.
- `core-ai-cli` is not installed in the sandbox; conversely session tokens do not work against `/api/mcp-hub/*`, `/api/skill-hub/*`, `/api/api-tools/*`, or `/api/agents/*`.
- Sandbox calls count against the session's quota and traces exactly like the agent's own tool calls; tools that are not attached to the agent are simply absent from the catalog.

### Migrating a skill to the hub

| In the script today | Replace with |
|---------------------|--------------|
| Hand-rolled MCP clients (`mcp_client.py`, `gbp_client.py`) plus `MCP_URL` / `*_AUTH_HEADER` env vars | `s.mcp["<server>"]["<tool>"](...)`; delete the client files and the env vars |
| Direct LiteLLM calls with prompts hardcoded in the script | One LLM_CALL definition per purpose (`seo-title-semantics`, `gbp-photo-quality`, …) attached to the agent; `s.llm_call["seo-title-semantics"](query=...)` |
| `*_BASE_URL` / `*_TOKEN` for internal services | `s.api["<app>"]["<service>"]["<operation>"](...)` with the app attached to the agent |
| Third-party endpoints with their own API keys (e.g. a vision API) | Register the capability as an MCP server or Service API and attach it to the agent (preferred); `sandboxConfig.env` only as a last resort, since any custom env bypasses the warm pool |
| SKILL.md telling the reader to "check whether these MCPs are configured" | Tell it to run `core-ai-sandbox catalog` and to ask the user to attach whatever is missing |
| SKILL.md telling the reader to test by running it in a sandbox | Keep the sandbox as the integration test, but develop with `FakeSession` unit tests and a plain `python script.py` locally — the SDK routes that through `core-ai-cli` (see "Running the same script locally") |

Migration is complete when `grep -E "LITELLM|MCP_URL|_TOKEN|_KEY|openai"` over the skill directory finds nothing and the agent's `sandboxConfig.env` is empty. Design: `docs/cn/design-sandbox-hub.md`.

### `core-ai-sandbox` CLI reference

| Option | Effect |
|--------|--------|
| `--args '<json object>'` / `--args-file F\|-` / `--arg k=v` (repeatable) | Call arguments; later sources win, `--arg` values are coerced using the tool's `input_schema` |
| `--kind mcp\|api\|llm_call\|agent\|builtin` | `tools`: restrict to one kind |
| `--timeout SEC` | `call`: total wait budget, default 120, max 600. On expiry the task keeps running |
| `--max-output N` | Truncate printed text (default 65536 chars) |
| `--json` / `--raw` / `--quiet` | Same meanings as the user-level hub commands |

Exit codes match the table above (0 success, 1 tool error, 2 usage, 3 not bound, 4 forbidden, 5 tool not found, 6 timeout). On 6 the call is still running server-side: the `--json` envelope carries `task_id` and `status`, and the Python SDK can keep polling that task (`Task.poll()` / `Task.wait()`); the CLI itself has no separate task subcommand yet.

## MCP-native alternative

Editors and agents that prefer MCP over a shell will be able to point one MCP server at `<server>/api/mcp-hub/mcp` with header `Authorization: Bearer <api key>` (planned; exposes `search_tools`, `describe_tool`, `call_tool`, later `search_skills`/`get_skill`). Today the shipped MCP endpoint is `<server>/api/api-tools/mcp` (API tools only).

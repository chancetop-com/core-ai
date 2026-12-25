---
description: Where to find Core AI's Java types, REST endpoints and CLI commands.
---

# API reference

Find what you need by how you use Core AI. The source is authoritative for types and endpoints. This page lists the ones you'll use most.

## Java framework {#agent}

| Type | What for |
| --- | --- |
| [`AgentBuilder`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/AgentBuilder.java) | Every agent setting |
| [`Node`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/Node.java) | `run(...)` and `getNodeStatus()` |
| [`ExecutionContext`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/ExecutionContext.java) | User, session and variables |
| [`LLMProvider`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/llm/LLMProvider.java) | Extend it to connect your own model service |
| [`LiteLLMProvider`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/llm/providers/LiteLLMProvider.java) | Any OpenAI-compatible service |
| [`StreamingCallback`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/llm/streaming/StreamingCallback.java) | Callbacks for streaming output |

Tutorial: [Agent basics](/en/tutorial-basic-agent)

## Tools {#tools}

| Type | What for |
| --- | --- |
| [`@CoreAiMethod`, `@CoreAiParameter`](https://github.com/chancetop-com/core-ai/tree/master/core-ai-api/src/main/java/ai/core/api/tool/function) | Declare a method as a tool |
| [`Functions`](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/tool/function/Functions.java) | Turn an annotated object into a list of tools |
| [Built-in tools](https://github.com/chancetop-com/core-ai/tree/master/core-ai/src/main/java/ai/core/tool) | Files, commands, web and more |

Tutorial: [Tools](/en/tutorial-tool-calling)

## REST endpoints {#rest}

Send `Authorization: Bearer coreai_...` in the request header. The [Server guide](/en/server#api) has complete examples.

| Endpoint | What it does |
| --- | --- |
| `POST /api/runs/agent/:agentId/trigger` | Run an agent in the background and return a `run_id` |
| `GET /api/runs/:id` | Get a run's status and result |
| `POST /api/runs/:id/cancel` | Cancel a run |
| `POST /api/sessions` | Create a conversation |
| `POST /api/sessions/:sessionId/messages` | Send a message |
| `PUT /api/sessions/events?agent-session-id=` | Subscribe to session events (SSE) |
| `POST /api/sessions/:sessionId/approve` | Approve or deny a tool call |
| `POST /api/webhook-triggers/:id` | Fire a webhook, using the trigger's own secret |

[All endpoints and data types](https://github.com/chancetop-com/core-ai/tree/master/core-ai-api/src/main/java/ai/core/api/server)

## CLI {#server-cli}

Add `--help` to any command to see its options:

```sh
core-ai-cli --help
core-ai-cli mcp call --help
```

More: [CLI guide](/en/cli) and the [full operation manual](/skills/core-ai-cli-manual/SKILL)

## Examples {#examples}

- [Offline agent](/en/framework#offline-agent): needs no key, copy and run
- [RAG](/en/tutorial-rag#example): index, search and answer

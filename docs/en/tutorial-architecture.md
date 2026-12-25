---
description: How Core AI's modules are organized, what happens during a run, and where to start reading the source.
---

# Architecture

<span class="legacy-anchor" id="architecture-and-runtime-boundaries"></span>
<span class="legacy-anchor" id="core-ai-architecture-deep-dive"></span>
<span class="legacy-anchor" id="table-of-contents"></span>
<span class="legacy-anchor" id="overall-architecture"></span>
<span class="legacy-anchor" id="layered-architecture-design"></span>
<span class="legacy-anchor" id="core-design-principles"></span>
<span class="legacy-anchor" id="agent-execution-engine"></span>
<span class="legacy-anchor" id="execution-flow-details"></span>
<span class="legacy-anchor" id="state-transition-mechanism"></span>
<span class="legacy-anchor" id="core-code-analysis"></span>
<span class="legacy-anchor" id="lifecycle-system"></span>
<span class="legacy-anchor" id="hook-point-design"></span>
<span class="legacy-anchor" id="abstractlifecycle-class"></span>
<span class="legacy-anchor" id="built-in-lifecycle-implementations"></span>
<span class="legacy-anchor" id="custom-lifecycle-example"></span>
<span class="legacy-anchor" id="tool-execution-mechanism"></span>
<span class="legacy-anchor" id="json-schema-auto-generation"></span>
<span class="legacy-anchor" id="type-mapping-table"></span>
<span class="legacy-anchor" id="schema-generation-core-logic"></span>
<span class="legacy-anchor" id="tool-execution-flow"></span>
<span class="legacy-anchor" id="tool-executor-core-code"></span>
<span class="legacy-anchor" id="message-processing-flow"></span>
<span class="legacy-anchor" id="message-types-and-structure"></span>
<span class="legacy-anchor" id="message-building-flow"></span>
<span class="legacy-anchor" id="flow-execution-engine"></span>
<span class="legacy-anchor" id="flow-graph-structure"></span>
<span class="legacy-anchor" id="flow-execution-process"></span>
<span class="legacy-anchor" id="edge-processing-logic"></span>
<span class="legacy-anchor" id="conditional-routing"></span>
<span class="legacy-anchor" id="tracing-and-telemetry"></span>
<span class="legacy-anchor" id="opentelemetry-integration"></span>
<span class="legacy-anchor" id="agenttracer-core-methods"></span>
<span class="legacy-anchor" id="trace-attribute-specification"></span>
<span class="legacy-anchor" id="summary"></span>
<span class="legacy-anchor" id="三部分与公共-api"></span>
<span class="legacy-anchor" id="agent-运行入口"></span>
<span class="legacy-anchor" id="工具与资源身份"></span>
<span class="legacy-anchor" id="上下文与编排"></span>
<span class="legacy-anchor" id="源码定位"></span>

This page is for people who want to extend Core AI or read its source. If you only use it, the [overview](overview.md) is enough.

## Modules {#modules}

<div class="architecture-map">
<div><strong>Entry points</strong><a href="/core-ai/en/desktop">Desktop</a><a href="/core-ai/en/cli">CLI</a><a href="/core-ai/en/server">Server and web console</a><span>Your Java application</span></div>
<div><strong>Agent execution</strong><span>core-ai framework</span><span>Models, tools, context</span></div>
<div><strong>Shared types</strong><span>core-ai-api</span><a href="/core-ai/en/api">Interfaces and data types</a></div>
</div>

| Folder | Contents |
| --- | --- |
| `core-ai` | The framework: agents, model providers, tools, memory, compression and RAG |
| `core-ai-api` | Interface definitions and shared data types |
| `core-ai-cli` | The terminal program, which is also the desktop engine |
| `core-ai-desktop` | The desktop client. It talks to the engine over standard input and output |
| `core-ai-server` | The service: sessions, runs, triggers, permissions and traces |
| `core-ai-frontend` | The web console for Server |
| `sdk` | Optional components such as vector stores |

## What happens during a run {#run}

1. Your code calls `agent.run(query, context)`.
2. The framework builds the prompt from the system prompt, skill descriptions, memories and RAG results.
3. It sends the messages to the model.
4. If the model asks for a tool, the framework runs it, adds the result to the conversation and goes back to step 3.
5. When the conversation gets close to the context limit, it is [compressed](tutorial-compression.md) before continuing.
6. When the model gives its final answer, the status becomes `COMPLETED`. If the run needs user input or a background task, it pauses.

The desktop app, the CLI and Server all follow this process. They differ in where input comes from and how permission is handled.

## Easily confused {#distinctions}

- **Local MCP and Server MCP are separate.** The CLI or desktop app starts local servers for your machine only. Server runs its own and grants access by account.
- **Java Flow and Server workflows are not interchangeable.** Flow is written in code. Workflows are edited in the web console and stored on Server.
- **Memory, compression and RAG solve different problems.** Memory stores facts about users, compression handles long conversations, and RAG finds documents.

## Where to start in the source {#source}

| To understand | Read |
| --- | --- |
| Runs and status | [Node.java](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/Node.java) |
| Every agent setting | [AgentBuilder.java](https://github.com/chancetop-com/core-ai/blob/master/core-ai/src/main/java/ai/core/agent/AgentBuilder.java) |
| CLI options | [Main.java](https://github.com/chancetop-com/core-ai/blob/master/core-ai-cli/src/main/java/Main.java) |
| Server startup | [ServerApp.java](https://github.com/chancetop-com/core-ai/blob/master/core-ai-server/src/main/java/ai/core/server/ServerApp.java) |

## Next steps {#next}

- [Server architecture](design-server-architecture.md)
- [Contribute](https://github.com/chancetop-com/core-ai/blob/master/AGENTS.md)

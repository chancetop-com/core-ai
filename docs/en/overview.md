---
description: What each of the four parts of Core AI does, and how they fit together.
---

# Overview

<span class="legacy-anchor" id="core-ai-overview"></span>
<span class="legacy-anchor" id="what-is-core-ai"></span>
<span class="legacy-anchor" id="core-features"></span>
<span class="legacy-anchor" id="_1-unified-llm-abstraction"></span>
<span class="legacy-anchor" id="_2-intelligent-agents"></span>
<span class="legacy-anchor" id="_3-tool-calling"></span>
<span class="legacy-anchor" id="_4-rag-retrieval-augmented-generation"></span>
<span class="legacy-anchor" id="_5-flow-orchestration"></span>
<span class="legacy-anchor" id="_6-observability"></span>
<span class="legacy-anchor" id="architecture-design"></span>
<span class="legacy-anchor" id="layered-architecture"></span>
<span class="legacy-anchor" id="modular-design"></span>
<span class="legacy-anchor" id="design-principles"></span>
<span class="legacy-anchor" id="_1-builder-pattern"></span>
<span class="legacy-anchor" id="_2-async-first"></span>
<span class="legacy-anchor" id="_3-extensibility"></span>
<span class="legacy-anchor" id="_4-production-ready"></span>
<span class="legacy-anchor" id="use-cases"></span>
<span class="legacy-anchor" id="technology-stack"></span>
<span class="legacy-anchor" id="open-source-ecosystem"></span>
<span class="legacy-anchor" id="选择入口"></span>
<span class="legacy-anchor" id="环境与版本"></span>
<span class="legacy-anchor" id="能力与前提"></span>
<span class="legacy-anchor" id="推荐阅读路径"></span>
<span class="legacy-anchor" id="验证范围"></span>

Core AI lets you use the same agent capabilities on your desktop, in the terminal, in a team service and in Java applications. It has four parts, all in one repository.

## The four parts {#parts}

| Part | For | What it does |
| --- | --- | --- |
| [Desktop](desktop.md) | People who want a graphical app | Local sessions, embedded browser, artifact previews, scheduled tasks |
| [CLI](cli.md) | People who work in a terminal, and scripts | Local sessions, one-off runs, editor integration, access to Server resources |
| [Server](server.md) | Teams and administrators | Manage agents, tools, skills, workflows and datasets, and inspect traces |
| [Java framework](framework.md) | Java developers | Build agents into your own application |

## How they fit together {#how-they-fit}

- **The CLI and Server are both built on the Java framework.** Tool calls, context compression and similar features share one implementation.
- **The desktop app bundles the CLI engine.** Both use `~/.core-ai` on your machine, so a session you start on the desktop can continue in the terminal with `core-ai-cli --continue`.
- **Server is optional.** The desktop app and the CLI work with your own model key. When you sign in, they can also use the models Server provides and the tools and agents you have access to.

## Which one to use {#choose}

- Just for yourself: the desktop app or the CLI.
- You want colleagues to use an agent you tuned, or you need schedules, chat apps or shared permissions: Server.
- You are building agents into a product: the Java framework. If the product is not written in Java, call Server through its [REST API](server.md#api).

## Terms {#terms}

| Term | Meaning |
| --- | --- |
| Agent | A configuration: prompt, model and the tools it can use |
| Tool | An action an agent can take, such as reading a file, querying a database or sending a request |
| Skill | A `SKILL.md` with scripts and reference files that teaches an agent one kind of task |
| Session | One continuous conversation that you can resume |
| Hub | Where the desktop app and the CLI find and call Server resources |

## Next steps

- [Quick start](quickstart.md): pick a route and get a first result
- [Architecture](tutorial-architecture.md): modules, and what happens during a run

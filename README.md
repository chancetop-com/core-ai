<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="./assets/core-ai-logo-v5-symbol-c-wordmark-dark.svg">
  <img src="./assets/core-ai-logo-v5-symbol-c-wordmark.svg" alt="Core AI" width="560">
</picture>

### One agent engine, from your desk to your team

Put agents to work from the desktop app or the terminal, manage them for your team on Server,<br>
and build them into your own apps with the Java framework.

[![CLI release](https://img.shields.io/github/v/release/chancetop-com/core-ai?label=CLI)](https://github.com/chancetop-com/core-ai/releases/latest)
[![Java 25](https://img.shields.io/badge/Java-25-blue.svg)](https://chancetop-com.github.io/core-ai/en/framework)
[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)

[Documentation](https://chancetop-com.github.io/core-ai/en/) · [中文官网](https://chancetop-com.github.io/core-ai/cn/) · [Releases](https://github.com/chancetop-com/core-ai/releases) · [Issues](https://github.com/chancetop-com/core-ai/issues)

**English** | [中文](README.zh-CN.md)

</div>

<div align="center">

<a href="https://chancetop-com.github.io/core-ai/en/#film"><img src="./assets/film/cover-en.jpg" alt="Watch the Core AI Desktop film: one message fixes a bakery's website, makes its photos and schedules a weekly check" width="840"></a>

**[Watch the film](https://chancetop-com.github.io/core-ai/en/#film)** (54 seconds): one message, the whole job.

</div>

## Choose a starting point

| Part | Use it to | You need | Get started |
| --- | --- | --- | --- |
| **Desktop** (preview) | Run local agents in a graphical app | An Apple silicon Mac or Windows x64 | [Install](#desktop) · [Guide](https://chancetop-com.github.io/core-ai/en/desktop) |
| **CLI** | Run agents in the terminal, in scripts and in your editor | macOS, Linux or Windows | [Install](#cli) · [Guide](https://chancetop-com.github.io/core-ai/en/cli) |
| **Server** | Share agents, tools and workflows with your team | Docker | [Deploy](#server) · [Guide](https://chancetop-com.github.io/core-ai/en/server) |
| **Java framework** | Build agents into your own application | JDK 25 | [Add it](#java-framework) · [Guide](https://chancetop-com.github.io/core-ai/en/framework) |

Each part works on its own, so start with one and add the others when you need them.

## What you can do

**On your computer (Desktop and CLI)**

- **Bring your own model.** Use OpenAI, DeepSeek, Azure OpenAI, OpenRouter, LiteLLM or any OpenAI-compatible service, or sign in to Server and use your team's models. The desktop app also works with your [ChatGPT plan](https://chancetop-com.github.io/core-ai/en/desktop#chatgpt-plan) and with [Antigravity](https://chancetop-com.github.io/core-ai/en/desktop#antigravity), and lets you switch models in the middle of a chat.
- **Decide how much the agent does alone.** Actions that need permission ask you first, and the desktop app lets you switch between three permission levels.
- **See what it did.** The desktop app shows file changes next to the conversation, and Trajectory lists every step with its duration.
- **Carry on after a restart.** Desktop sessions that were still working when you quit, updated or rebooted continue by themselves.
- **Move between window and terminal.** Both read the same sessions, so `core-ai-cli --continue` picks up where the desktop app stopped.
- **Work beyond files and commands.** The desktop app has an embedded browser, a terminal and scheduled tasks. It can control native apps once you turn that on, and generate images and videos when you are signed in to Server.
- **Extend it** with MCP servers, skills, sub-agents and hooks.

**With your team (Server)**

- **Draft, test, publish.** Edits to an agent reach other people only after you publish them.
- **Evaluate before you publish.** Score an agent on a fixed dataset and compare the result with a baseline.
- **Approve before it acts.** MCP and API tools can wait until someone agrees.
- **Start agents from anywhere**: web chat, Slack, Telegram, a schedule, a webhook or the REST API.
- **Build workflows on a canvas** that connects agents, HTTP calls, code, branches and human approval.
- **Trace every run**, with the duration, tool calls and token usage of each step.
- **Isolate execution** in Docker or Kubernetes sandboxes.

**In your code (Java framework)**

- **Turn Java methods into tools** with one annotation, and require approval for risky ones.
- **Use the rest when you need it**: MCP, skills, memory, context compression, and RAG with Milvus or HNSWLib.

## Quick start

### Desktop

1. Download the latest `desktop-v*` build from [Releases](https://github.com/chancetop-com/core-ai/releases?q=desktop&expanded=true): the `.dmg` for Mac or the `.exe` for Windows.
2. Install and open it. The Mac app is notarized by Apple. The Windows installer isn't signed yet, so you need to [approve it](https://chancetop-com.github.io/core-ai/en/desktop#install) the first time.
3. Add a model key or connect your ChatGPT plan in **Settings → Models & Gateway**, or sign in to Server with the account button at the bottom left.
4. Select **New chat** and describe a task.

### CLI

**1. Install.** Release packages include the runtime, so you don't need Java. On macOS:

```sh
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-darwin.tar.gz | tar xz
chmod +x core-ai-cli-darwin
sudo mv core-ai-cli-darwin /usr/local/bin/core-ai-cli
core-ai-cli --version
```

<details>
<summary>Linux</summary>

```sh
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-linux.tar.gz | tar xz
chmod +x core-ai-cli-linux
sudo mv core-ai-cli-linux /usr/local/bin/core-ai-cli
core-ai-cli --version
```

</details>

<details>
<summary>Windows (PowerShell)</summary>

```powershell
mkdir "$env:USERPROFILE\bin" -Force
Invoke-WebRequest https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-windows.zip -OutFile core-ai-cli.zip
Expand-Archive core-ai-cli.zip -DestinationPath core-ai-cli -Force
Move-Item core-ai-cli\core-ai-cli-windows.exe "$env:USERPROFILE\bin\core-ai-cli.exe" -Force
# Add %USERPROFILE%\bin to your user PATH, then reopen the terminal
```

</details>

**2. Set up a model.** Put your own key in `~/.core-ai/agent.properties`:

```properties
openai.api.base=https://api.openai.com/v1
openai.api.key=<your key>
openai.model=<model name>
```

If your team has a Server, sign in to use its models instead:

```sh
core-ai-cli --login https://core-ai.example.com
```

**3. Start** in your project folder:

```sh
core-ai-cli                                             # Start a conversation
core-ai-cli --continue                                  # Continue the latest session
core-ai-cli --prompt "Explain what this project does"   # Run once and exit
```

### Server

These steps are for trying Server on your own machine with Docker Compose.

**1.** Get the files and create the data volume:

```sh
git clone https://github.com/chancetop-com/core-ai.git
cd core-ai
docker volume create core-ai_postgres-data
```

**2.** Create `docker-compose.override.local.yml` with your own password and encryption key. Don't commit this file:

```yaml
services:
  core-ai-server:
    environment:
      SYS_ADMIN_EMAIL: "you@example.com"
      SYS_ADMIN_PASSWORD: "<sign-in password>"
      SYS_GATEWAY_SECRET_KEY: "<random string>"
      SYS_SANDBOX_PROVIDER: "none"
```

`SYS_GATEWAY_SECRET_KEY` encrypts the model keys you save, so don't change it later. `none` keeps the sandbox off until you [set it up](https://chancetop-com.github.io/core-ai/en/server#sandbox).

**3.** Start it. The database tables are created automatically:

```sh
docker compose -f docker-compose.local.yml -f docker-compose.override.local.yml up -d
```

**4.** Open `https://localhost:8443`, accept the self-signed certificate and sign in. Add a provider and model in **Gateway**, then [create your first agent](https://chancetop-com.github.io/core-ai/en/server#first-agent).

Before you deploy it for a team, read the [production checklist](https://chancetop-com.github.io/core-ai/en/server#production).

### Java framework

Add the repositories and dependencies to `build.gradle.kts`. The tool annotations are in `core-ai-api`:

```kotlin
repositories {
    mavenCentral()
    maven("https://neowu.github.io/maven-repo/")
    maven("https://chancetop-com.github.io/maven-repo/")
}

dependencies {
    implementation("com.chancetop:core-ai:1.4.0-SNAPSHOT")
    implementation("com.chancetop:core-ai-api:1.4.0-SNAPSHOT")
}
```

Annotate a method to make it a tool, then give it to an agent:

```java
import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.tool.function.CoreAiMethod;
import ai.core.api.tool.function.CoreAiParameter;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.tool.function.Functions;

public class OrderAgent {
    public static void main(String[] args) {
        var model = System.getenv("LLM_MODEL");
        // Works with any OpenAI-compatible service, for example https://api.openai.com/v1
        var provider = new LiteLLMProvider(new LLMProviderConfig(model, 0.7, null),
            System.getenv("LLM_BASE_URL"), System.getenv("LLM_API_KEY"));
        var agent = Agent.builder()
            .name("order-agent")
            .llmProvider(provider)
            .model(model)
            .toolCalls(Functions.from(new OrderTools()))
            .build();
        System.out.println(agent.run("Where is order A-1042?", ExecutionContext.empty()));
    }

    public static class OrderTools {
        @CoreAiMethod(name = "find_order", description = "Find an order by its number. Returns status and delivery date.")
        public String findOrder(@CoreAiParameter(name = "order_id", description = "Order number, for example A-1042") String orderId) {
            return orderId + ": shipped, arrives on Friday";
        }
    }
}
```

No model key yet? Start with the [offline example](https://chancetop-com.github.io/core-ai/en/framework#offline-agent).

## How it fits together

```mermaid
flowchart TB
    desktop["Desktop"] --> cli["CLI<br/>(also the desktop engine)"]
    clients["Web console, REST API,<br/>Slack, Telegram"] --> server["Server"]
    cli -. "sign in to use team models,<br/>tools and agents" .-> server
    cli --> framework["Java framework"]
    server --> framework
    app["Your Java application"] --> framework
```

The CLI, Server and your own application all run agents on the same Java framework. The desktop app bundles the CLI engine, and the two share sessions and settings in `~/.core-ai`.

| Folder | Contents |
| --- | --- |
| [`core-ai`](core-ai) | The framework: agents, model providers, tools, memory, compression and RAG |
| [`core-ai-api`](core-ai-api) | Interface definitions and shared data types |
| [`core-ai-cli`](core-ai-cli) | The terminal program, which is also the desktop engine |
| [`core-ai-desktop`](core-ai-desktop) | The Electron desktop app |
| [`core-ai-server`](core-ai-server) | The service: sessions, runs, triggers, permissions and traces |
| [`core-ai-frontend`](core-ai-frontend) | The web console for Server |
| [`core-ai-sandbox-runtime`](core-ai-sandbox-runtime) | The program that runs commands and file operations inside a sandbox |
| [`sdk`](sdk) | Vector stores, the skill script SDK and the desktop plugin SDK |

## Build from source

You need JDK 25. The Gradle Wrapper is in the repository. In Windows PowerShell, use `.\gradlew.bat`.

| Task | Command | Also needs |
| --- | --- | --- |
| Run the CLI | `./gradlew :core-ai-cli:run --args='--help'` | |
| Compile the native CLI | `./gradlew :core-ai-cli:nativeCompile` | GraalVM JDK 25 |
| Run Server | `./gradlew :core-ai-server:run` | PostgreSQL 16. See the [Server notes](core-ai-server/README.md) |
| Build the web console | `npm install --legacy-peer-deps && npm run build` in `core-ai-frontend/` | Node.js 22 |
| Build the desktop app | See the [desktop notes](core-ai-desktop/README.md) | Node.js 22 |
| Run the tests | `./gradlew test` | |

## Documentation

- **Start**: [Quick start](https://chancetop-com.github.io/core-ai/en/quickstart) · [Overview](https://chancetop-com.github.io/core-ai/en/overview) · [CLI troubleshooting](https://chancetop-com.github.io/core-ai/en/cli-troubleshooting)
- **Build**: [Framework tutorials](https://chancetop-com.github.io/core-ai/en/tutorials) · [API reference](https://chancetop-com.github.io/core-ai/en/api) · [Architecture](https://chancetop-com.github.io/core-ai/en/tutorial-architecture)
- **Extend**: [Skills](https://chancetop-com.github.io/core-ai/en/skills) for the desktop app, the CLI, Claude Code and Codex

## Contributing

- **Report a problem**: open an [issue](https://github.com/chancetop-com/core-ai/issues) with the version, the steps to reproduce it and the error. Remove keys and personal data first.
- **Change code**: follow [AGENTS.md](AGENTS.md) and run the checks for the modules you touch.
- **Change documentation**: in `docs/`, run `npm ci`, `npm run build` and `npm run check:links`. You need Node.js 20 and Python 3.

In your pull request, say what you tested.

## License

This project is licensed under the [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE) (`LicenseRef-MITNC-1.0`), a source-available license derived from MIT that grants MIT-style permissions to everyone except Anthropic, PBC and its affiliates, personnel acting on its behalf, crawlers, training/evaluation pipelines, products, and internal research models. See [LICENSE](LICENSE) for the full text.

Third-party components and bundled upstream skills (such as `browser-use`, `gui-automation`, and `ocg`) retain their respective original licenses as documented in their `SOURCE.md` / `LICENSE` files.

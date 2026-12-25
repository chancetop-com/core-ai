<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="./assets/core-ai-logo-v5-symbol-c-wordmark-dark.svg">
    <img src="./assets/core-ai-logo-v5-symbol-c-wordmark.svg" alt="core-ai" width="640">
  </picture>
</p>

<div align="center">

[![Java Source](https://img.shields.io/badge/Java%20source-25-blue.svg)](https://www.oracle.com/java/)
[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)
[![Documentation](https://img.shields.io/badge/Documentation-Available-brightgreen.svg)](https://chancetop-com.github.io/core-ai/en/)
[![GitHub Stars](https://img.shields.io/github/stars/chancetop-com/core-ai?style=social)](https://github.com/chancetop-com/core-ai)

[English](README.md) | [中文](README.zh-CN.md)

</div>

# Core AI

## 中文官网

**[访问 Core AI 中文官网 →](https://chancetop-com.github.io/core-ai/cn/)** · [English documentation](https://chancetop-com.github.io/core-ai/en/)

Core AI lets you use the same agent capabilities on your desktop, in the terminal, in a team service and in Java applications.

## Choose a starting point

| Part | What it is for | Start here |
| --- | --- | --- |
| **Desktop** | Run local agents in a graphical app with an embedded browser, artifact previews and scheduled tasks (preview) | [Desktop guide](https://chancetop-com.github.io/core-ai/en/desktop) |
| **CLI** | Use agents in the terminal and in scripts, connect an editor, and call resources on Server | [CLI guide](https://chancetop-com.github.io/core-ai/en/cli) |
| **Server** | An agent platform for teams: manage agents, tools, skills and workflows, and inspect traces | [Server guide](https://chancetop-com.github.io/core-ai/en/server) |
| **Java framework** | Build agents into your own Java application | [Framework guide](https://chancetop-com.github.io/core-ai/en/framework) |

Each part works on its own. The desktop app bundles the CLI engine, and both share the sessions and settings in `~/.core-ai`. The CLI and Server are both built on the Java framework.

![Desktop app: sessions, conversation and workspace](./docs/imgs/desktop/desktop-chat.png)

## Quick start

### Desktop

Download the latest `desktop-v*` build from [Releases](https://github.com/chancetop-com/core-ai/releases?q=desktop&expanded=true), for Apple silicon Macs and Windows x64. Preview builds are not fully signed yet, so you need to [approve the app](https://chancetop-com.github.io/core-ai/en/desktop#install) the first time.

### CLI

On macOS:

```sh
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-darwin.tar.gz | tar xz
chmod +x core-ai-cli-darwin
sudo mv core-ai-cli-darwin /usr/local/bin/core-ai-cli
core-ai-cli --version
```

On Linux, replace `darwin` with `linux` in the file names. For Windows, see the [installation steps](https://chancetop-com.github.io/core-ai/en/cli#install). Release packages include the runtime, so you don't need Java.

Then set up a model. Choose one:

```sh
# Sign in to your team's Server and use its models
core-ai-cli --login https://core-ai.example.com
```

```properties
# Or use your own key in ~/.core-ai/agent.properties
openai.api.base=https://api.openai.com/v1
openai.api.key=<your key>
openai.model=<model name>
```

Run `core-ai-cli` in a project folder to start a conversation.

### Server

Try it on your own machine with Compose. You need Docker:

```sh
git clone https://github.com/chancetop-com/core-ai.git
cd core-ai
docker volume create core-ai_postgres-data
docker volume create core-ai_redis-data
```

Before you start it, follow the [deployment steps](https://chancetop-com.github.io/core-ai/en/server#deploy) to set an administrator password and an encryption key. Server creates its database tables when it starts.

### Java framework

You need JDK 25. Add the repositories and the dependency to a Gradle project:

```kotlin
repositories {
    mavenCentral()
    maven("https://neowu.github.io/maven-repo/")
    maven("https://chancetop-com.github.io/maven-repo/")
}

dependencies {
    implementation("com.chancetop:core-ai:1.4.0-SNAPSHOT")
}
```

Then run the [offline example](https://chancetop-com.github.io/core-ai/en/framework#offline-agent), which needs no key.

## Run from source

You need JDK 25. Use the Gradle Wrapper in the repository:

```sh
git clone https://github.com/chancetop-com/core-ai.git
cd core-ai
./gradlew :core-ai-cli:run --args='--help'
```

| Task | Command | Also needs |
| --- | --- | --- |
| Compile the native CLI | `./gradlew :core-ai-cli:nativeCompile` | GraalVM JDK 25 |
| Run Server | `./gradlew :core-ai-server:run` | PostgreSQL and Redis. See the [Server notes](core-ai-server/README.md) |
| Build the web console | `npm install --legacy-peer-deps` and `npm run build` in `core-ai-frontend/` | Node.js 22 |
| Build the desktop app | See the [desktop notes](core-ai-desktop/README.md) | Node.js |

In Windows PowerShell, use `.\gradlew.bat`.

## Documentation

- [Quick start](https://chancetop-com.github.io/core-ai/en/quickstart)
- [Tutorials](https://chancetop-com.github.io/core-ai/en/tutorials): build agents with the Java framework
- [Skills](https://chancetop-com.github.io/core-ai/en/skills): install them in the desktop app, the CLI, Claude Code and Codex
- [API reference](https://chancetop-com.github.io/core-ai/en/api)
- [CLI troubleshooting](https://chancetop-com.github.io/core-ai/en/cli-troubleshooting)

## Contributing

Submit versions, reproduction steps and sanitized errors through [Issues](https://github.com/chancetop-com/core-ai/issues). Follow [AGENTS.md](AGENTS.md) and relevant module checks for code changes. For documentation, run `npm ci`, `npm run build` and `npm run check:links` in `docs/` (current docs CI uses Node 20 and Python 3). Include the scope of validation.

## License

This project is licensed under the [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE) (`LicenseRef-MITNC-1.0`), a source-available license derived from MIT that grants MIT-style permissions to everyone except Anthropic, PBC and its affiliates, personnel acting on its behalf, crawlers, training/evaluation pipelines, products, and internal research models. See [LICENSE](LICENSE) for the full text.

Third-party components and bundled upstream skills (such as `browser-use`, `gui-automation`, and `ocg`) retain their respective original licenses as documented in their `SOURCE.md` / `LICENSE` files.

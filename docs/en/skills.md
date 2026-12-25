---
description: "Skills you can install: the CLI manual, browser control, native apps and chat, for Core AI, Claude Code and Codex."
---

# Skills

A skill teaches an agent how to do one kind of task. You can install these in the desktop app and the CLI, and in tools such as Claude Code and Codex. To write your own, see the [skills tutorial](tutorial-skills.md).

## Available skills {#list}

| Skill | Lets the agent | Also needs | Download |
| --- | --- | --- | --- |
| [core-ai-cli-manual](#core-ai-cli-manual) | Use `core-ai-cli` correctly to find and call Server resources | `core-ai-cli` | [zip](/skills/core-ai-cli-manual.zip) |
| [browser-use](#browser-use) | Open web pages, click, type and take screenshots | `browser-use` | [zip](/skills/browser-use.zip) |
| [gui-automation](#gui-automation) | Work in native apps | `cua` | [zip](/skills/gui-automation.zip) |
| [ocg](#ocg) | Read and send QQ, WeChat, Telegram, DingTalk and Discord messages | `ocg` | [zip](/skills/ocg.zip) |
| [core-ai-session-sample](#samples) | Follow a complete Python SDK example | Python | [zip](/skills/core-ai-session-sample.zip) |
| [session-probe](#samples) | See which tools and data the current session can use | Python | [zip](/skills/session-probe.zip) |

## Install {#install}

**The desktop app** already includes the first four, so there is nothing to download. For browser, native app and chat skills, follow the prompts in **Settings** to install the programs they need.

**Other tools**: download the zip and extract it to the right folder.

| Tool | Folder |
| --- | --- |
| core-ai-cli | `~/.core-ai/skills/`, or `.core-ai/skills/` in a project |
| Claude Code | `~/.claude/skills/`, or `.claude/skills/` in a project |
| Codex | `~/.agents/skills/`, or `.agents/skills/` in a project |

For example, for Claude Code:

::: code-group

```sh [macOS / Linux]
curl -LO https://chancetop-com.github.io/core-ai/skills/core-ai-cli-manual.zip
unzip core-ai-cli-manual.zip -d ~/.claude/skills/
```

```powershell [Windows]
Invoke-WebRequest https://chancetop-com.github.io/core-ai/skills/core-ai-cli-manual.zip -OutFile core-ai-cli-manual.zip
Expand-Archive core-ai-cli-manual.zip -DestinationPath "$env:USERPROFILE\.claude\skills"
```

:::

Codex can also install from GitHub. Type this in a session:

```text
$skill-installer install https://github.com/chancetop-com/core-ai/tree/master/docs/skills/core-ai-cli-manual
```

To check versions and contents from a script, read [manifest.json](https://chancetop-com.github.io/core-ai/skills/manifest.json).

## core-ai-cli-manual {#core-ai-cli-manual}

The full operation manual for `core-ai-cli`, written for both people and agents.

| Page | Contents |
| --- | --- |
| [Manual home](/skills/core-ai-cli-manual/SKILL) | Installation, upgrades and an overview of settings files |
| [Call Server resources](/skills/core-ai-cli-manual/references/hub) | How to search, describe and call, plus exit codes and the Python SDK |
| [All settings](/skills/core-ai-cli-manual/references/agent-properties) | Every `agent.properties` key and its default |
| [Modes and commands](/skills/core-ai-cli-manual/references/cli-modes) | Startup options, session commands and custom agents |
| [Hooks](/skills/core-ai-cli-manual/references/hooks) | Run scripts at specific moments |
| [Local MCP](/skills/core-ai-cli-manual/references/mcp) | Add MCP servers |
| [Memory](/skills/core-ai-cli-manual/references/memory) | Where it is stored and how to configure it |
| [Model providers](/skills/core-ai-cli-manual/references/providers) | Example settings for each provider |

Source and license: [SOURCE](/skills/core-ai-cli-manual/SOURCE)

## browser-use {#browser-use}

Controls a browser directly to open pages, click, type, read content and take screenshots. In the desktop app, it works in the embedded browser.

Install the program it depends on first:

```sh
uv tool install browser-use
```

[Instructions](/skills/browser-use/SKILL), [source and license](/skills/browser-use/SOURCE)

## gui-automation {#gui-automation}

Takes screenshots, clicks, types, drags and manages windows, for software that has no command line or web version.

In the desktop app, **Settings → MCP & Tools → Computer use** handles installation and system permissions in one go. For other tools, install `cua` yourself.

[Instructions](/skills/gui-automation/SKILL), [command reference](/skills/gui-automation/references/command-reference), [source and license](/skills/gui-automation/SOURCE)

## ocg {#ocg}

Lets the agent read and reply to messages in chat apps. Account details and QR sign-in stay on your own computer.

```sh
npm install -g openclaw-channel-gateway
ocg doctor
```

WeChat also needs the `@tencent-weixin/openclaw-weixin` plugin and a QR code sign-in.

[Instructions](/skills/ocg/SKILL), [source and license](/skills/ocg/SOURCE)

## Sample skills {#samples}

Useful references when you write your own:

- [core-ai-session-sample](/skills/core-ai-session-sample/SKILL): one Python script that runs both on your machine and in a Server sandbox
- [session-probe](/skills/session-probe/SKILL): lists the current session's identity, tools and datasets

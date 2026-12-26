---
description: Install core-ai-cli, set up a model, use agents in the terminal and in scripts, and call resources on Server.
---

# CLI

<span class="legacy-anchor" id="cli-guide"></span>
<span class="legacy-anchor" id="更多操作"></span>

`core-ai-cli` is an agent in your terminal. Use it for conversations, run it once from a script, or let other tools use it to call resources on Server.

<span class="legacy-anchor" id="安装与确认"></span>

## Install {#install}

Release packages include the runtime, so you don't need Java.

::: code-group

```sh [macOS]
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-darwin.tar.gz | tar xz
chmod +x core-ai-cli-darwin
sudo mv core-ai-cli-darwin /usr/local/bin/core-ai-cli
```

```sh [Linux]
curl -L https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-linux.tar.gz | tar xz
chmod +x core-ai-cli-linux
sudo mv core-ai-cli-linux /usr/local/bin/core-ai-cli
```

```powershell [Windows]
mkdir "$env:USERPROFILE\bin" -Force
Invoke-WebRequest https://github.com/chancetop-com/core-ai/releases/latest/download/core-ai-cli-windows.zip -OutFile core-ai-cli.zip
Expand-Archive core-ai-cli.zip -DestinationPath core-ai-cli -Force
Move-Item core-ai-cli\core-ai-cli-windows.exe "$env:USERPROFILE\bin\core-ai-cli.exe" -Force
# Add %USERPROFILE%\bin to your user PATH, then reopen the terminal
```

:::

Check the installation:

```sh
core-ai-cli --version
```

If the command is not found or the version is wrong, see [Troubleshooting](cli-troubleshooting.md).

## Set up a model {#configure-model}

Choose one. If neither is set up, the CLI asks you to sign in to a Server when it starts.

### Sign in to Server {#login}

```sh
core-ai-cli --login https://core-ai.example.com
```

Approve the request in your browser, or paste an API key. After that, conversations use the models Server provides, and you can [call resources on Server](#connect-server).

<span class="legacy-anchor" id="独立模型与工作区"></span>

### Use your own key {#own-key}

Create `~/.core-ai/agent.properties` and fill in the settings for your provider:

::: code-group

```properties [OpenAI-compatible]
openai.api.base=https://api.openai.com/v1
openai.api.key=<your key>
openai.model=<model name>
```

```properties [DeepSeek]
deepseek.api.key=<your key>
deepseek.model=deepseek-chat
```

```properties [OpenRouter]
openrouter.api.key=<your key>
openrouter.model=<model name>
```

```properties [Azure OpenAI]
azure.api.base=<resource URL>
azure.api.key=<your key>
azure.model=<deployment name>
```

```properties [LiteLLM]
litellm.api.base=http://localhost:4000
litellm.api.key=<your key>
litellm.model=<model name>
```

:::

To add providers or switch models later, type `/model` in a session. Providers added through `/model` or desktop settings are saved in `~/.core-ai/llm-providers.json`.

## Start and resume sessions {#sessions}

Start the CLI in your project folder. It uses the current folder as the workspace:

```sh
cd my-project
core-ai-cli
```

```sh
core-ai-cli --continue                          # Continue the latest session
core-ai-cli --resume                            # Choose from recent sessions
core-ai-cli --resume cli-20261225-150533-ta4a   # Continue a specific session
core-ai-cli --continue --fork                   # Branch off the latest session and leave it unchanged
```

Sessions are saved in `~/.core-ai/sessions/` and shared with the desktop app.

Actions that need permission ask you first. Subagents ask too: each question names the subagent, and several are asked one after another. If one appears while you are typing, your text comes back once you have answered. When you deny a subagent, it skips that action, finishes the rest and says what it left out; denying the main agent ends the turn. `--dangerously-skip-permissions` skips every prompt, so use it only in an isolated environment.

## Commands in a session {#commands}

Type `/` to open the command list. The most useful ones:

| Command | What it does |
| --- | --- |
| `/help` | Show all commands |
| `/model` | Choose a model or add a provider |
| `/thinking` | Set how much the current model thinks, shared with the desktop app |
| `/compact` | Compress older messages to free up context |
| `/undo` | Remove the last message and its reply |
| `/resume` | Switch to an earlier session |
| `/stats` | Show token usage |
| `/export` | Export the session as Markdown |
| `/init` | Create project instructions in `.core-ai/AGENTS.md` |
| `/exit` | Quit |

## Add project instructions and tools {#project-files}

These files go in the project's `.core-ai/` folder and apply only to that project:

| File | What for |
| --- | --- |
| `AGENTS.md` | Tells the agent about project conventions. Read in every session |
| `agent.properties` | Overrides global settings |
| `MCP.json` | Adds local MCP servers |
| `skills/` | Skills for this project |
| `agents/` | Custom sub-agents |
| `hooks.json` | Runs scripts at specific moments |

For example, add an MCP server:

```json
{
  "playwright": {
    "command": "npx",
    "args": ["@playwright/mcp@latest", "--isolated"]
  }
}
```

Restart, then use `/mcp` to check the connection.

## Use it in scripts {#headless}

`--prompt` runs once and exits:

```sh
core-ai-cli --prompt "Summarize the latest release in CHANGELOG.md"
```

When nobody can answer, because the command does not run in a terminal, actions that need permission are denied and the output says so. List the tools the script may use in `.core-ai/tool-permissions.json`.

Add `--continue` to build on the previous run:

```sh
core-ai-cli --continue --prompt "Now translate it into French"
```

Set limits to stay within budget:

```sh
core-ai-cli --time-limit-seconds 300 --cost-budget-usd 0.5 --prompt "Run the tests and fix any failures"
```

## Connect an editor {#acp}

In an editor that supports the [Agent Client Protocol](https://agentclientprotocol.com), set the launch command to:

```sh
core-ai-cli --acp-agent
```

Editor conversations also appear in the terminal and in Desktop, and you can continue them there. To go on with an earlier session in the editor, start a new session and enter `/resume <sessionId>` first: it continues a copy, and the original stays as it is.

<span class="legacy-anchor" id="连接-server"></span>

## Call resources on Server {#connect-server}

Once you are signed in, you can find and call tools on Server without starting a session. Claude Code, Codex and CI can use it the same way.

Follow this order, and don't guess names:

```sh
# 1. Find a tool
core-ai-cli mcp search "order" --json

# 2. Check its parameters
core-ai-cli mcp describe <server>/<tool> --json

# 3. Call it
core-ai-cli mcp call <server>/<tool> --args-file args.json --json
```

Other resources work in a similar way:

| Command | Resource |
| --- | --- |
| `catalog` | Lists the tools, APIs, agents and knowledge spaces you can use |
| `mcp` | MCP tools |
| `api-tool` | Registered HTTP APIs |
| `agent` | Agents on Server |
| `skill` | Skills, which you can download |
| `knowledge` | Knowledge spaces |
| `dataset`, `report` | Datasets and reports |

Give a task and a local file to an agent on Server:

```sh
core-ai-cli agent run "Report assistant" --task "Write this week's summary from the attachment" --attach-file notes.md
```

If a task takes longer than the wait time, it keeps running on Server.

Use the exit code to check the result:

| Exit code | Meaning | What to do |
| --- | --- | --- |
| 0 | Success | |
| 1 | The tool failed, or Server returned an error | Read the returned error |
| 2 | The command or arguments are wrong | Check `--help` |
| 3 | Not signed in, or the sign-in expired | Run `--login` again |
| 4 | No permission | Ask your administrator for access |
| 5 | Resource not found | Run `search` again and check the name |
| 6 | Timed out waiting | An agent task may still be running, so check its status |
| 7 | The agent is waiting for your reply | Answer with `agent reply` |

## Read and edit knowledge spaces {#knowledge}

The space must allow CLI access, and you need permission to use it.

```sh
core-ai-cli knowledge spaces                                      # Spaces you can access
core-ai-cli knowledge ls "Engineering Handbook"                   # Contents
core-ai-cli knowledge grep "Engineering Handbook" "order refund"  # Search
core-ai-cli knowledge read "Engineering Handbook" /processes/order-refund.md
```

**Edit a document**: you submit a proposal, and it takes effect when a space editor approves it.

```sh
core-ai-cli knowledge propose "Biz Processes" --mode append --doc /processes/order-refund.md \
  --base-version 3 --new-text "- Holiday refunds move to the next business day" --reason "Add the holiday rule"
```

**Sync a folder**: mirror local or Git Markdown files as read-only documents, for example from CI. Use `--dry-run` first to see what would change.

```sh
core-ai-cli knowledge sync "Engineering Handbook" ./docs --prefix /eng/ \
  --source-url-base https://github.com/org/repo/blob/main/docs/ \
  --source-version "$(git log -1 --format=%ct)" --source-ref "git:$(git rev-parse --short HEAD)" --prune
```

`--prune` archives documents you deleted locally. `--source-version` must keep increasing, otherwise older content is skipped.

## Upgrade {#upgrade}

```sh
core-ai-cli --upgrade
```

The new version replaces the current program. If that folder is not writable, it installs to `~/.core-ai/bin/`, which you then need to add to your PATH.

## Next steps

- [CLI troubleshooting](cli-troubleshooting.md)
- [Full operation manual](/skills/core-ai-cli-manual/SKILL): every setting, plus hooks, memory and MCP
- [Write skills for the CLI](tutorial-skills.md)

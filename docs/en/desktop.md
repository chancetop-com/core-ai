---
description: Install the Core AI desktop app, set up a model, and use the browser, scheduled tasks and Computer use.
---

# Desktop

<span class="legacy-anchor" id="desktop-guide"></span>
<span class="legacy-anchor" id="validation-scope"></span>

Run local agents in a window. They can read and write files, run commands and work with web pages, and you can preview the files they create right next to the conversation. The installer includes the CLI engine, so there is nothing else to install.

See it work first: [watch the 54-second film](/en/#film).

![Desktop app with projects on the left, the conversation in the middle and the Changes panel on the right](../imgs/desktop/desktop-chat.png)

<span class="legacy-anchor" id="download-and-first-run"></span>

## Install {#install}

Download the latest `desktop-v*` build from [Releases](https://github.com/chancetop-com/core-ai/releases?q=desktop&expanded=true).

| System | Download |
| --- | --- |
| macOS (Apple silicon) | `core-ai-desktop-mac-arm64.dmg` |
| Windows x64 | `core-ai-desktop-win-x64.exe` |

The Mac app is signed and notarized by Apple. The first time you open it, macOS only asks you to confirm.

::: warning Approve the app on Windows
The Windows installer isn't signed yet. When SmartScreen appears, select More info, then Run anyway.
:::

## Set up a model {#configure-model}

Pick one, or combine them:

- **Your own key**: open **Settings → Models & Gateway** and add a provider, key and model. Keys are stored on your machine in `~/.core-ai/llm-providers.json`.
- **Your team's models**: sign in to Server with the account button at the bottom left and choose from the models it provides.
- **Your ChatGPT plan**: see below.
- **Antigravity**: the Antigravity CLI on your machine does the work in the chat, see below.

The button below the message box shows the model and how much it thinks. Open it to switch at any time, also in the middle of a chat. The models you used recently come first, the rest are listed by source below them, and you can type to search all of them. What you pick there applies to that chat only.

Choose what new chats start with in **Settings → Models & Gateway → Default model**. When you switch models in a new chat, you can also select **Use for new chats** in the message that appears. Chats from your phone and the CLI use this model too.

**Thinking**, at the bottom of that menu, sets how much the model thinks. Each model lists the levels it supports and remembers your last choice, which applies to every chat that uses it. **Default** leaves it to the model.

### Use your ChatGPT plan {#chatgpt-plan}

With a ChatGPT plan, you can use the models it includes without an API key:

1. Open **Settings → Models & Gateway** and select **Continue with ChatGPT**.
2. Sign in in the browser and allow core-ai to use your plan.
3. Back in the app, pick one of the plan's models below the message box.

While you use one of these models, **Using ChatGPT plan** is shown below the message box. The usage counts towards your ChatGPT plan. Select **Manage usage** to check it or to set a limit for core-ai. When a limit is reached, the conversation stops and tells you; it never switches to another way of paying.

- This is a permission of its own. Being signed in to Codex does not cover it.
- The sign-in is stored on your machine in `~/.core-ai/chatgpt-plan.json` and sent only to OpenAI. **Sign out** also ends the permission's session.
- To use another account, select **Add account**.
- When the sign-in expires, the card asks you to sign in again. Select **Remove** if you no longer want the connection.
- OpenAI decides which accounts, workspaces and regions can use this.

### Chat in Antigravity {#antigravity}

With a Google plan and the Antigravity CLI (`agy`) installed, you can use it for chats in the app:

1. Install `agy` as [Google describes](https://antigravity.google/docs/getting-started?tab=cli).
2. Open **Settings → Models & Gateway** and select **Connect** on the **Use Antigravity** card. If `agy` is not signed in yet, a browser opens for you to sign in to Google. Paste the code from the last page back into the app.
3. Open **Antigravity** in the model menu below the message box and pick a model.

This differs from the other sources. Google allows other apps to be a window for Antigravity, but not to use it as a source of model answers. So `agy` does the work in these chats, with its own tools, settings and history, and the app shows what happens and asks for your approval.

- You can move a chat to Antigravity, or from it to another model, at any point. Each side sees what was said before, but not the tool calls of the other. When you move to Antigravity, it gets those messages together with your next one; of a very long chat, only the most recent part.
- Core AI's skills, memory, MCP servers, subagents, undo, compaction and forks aren't available in these chats.
- The usage counts towards your Google plan. **Plans** at the top of the **Usage** page shows what is left. When it is used up, the chat stops and tells you when it resets.
- You approve commands and file changes in the app as usual. Your approval policy and saved rules apply.
- If a project brings its own Antigravity hooks, MCP servers, plugins or agents, you are asked before Antigravity starts, because they run commands on your machine directly. After **Always allow**, you are asked again only when those files change.
- The app doesn't read or store your Google sign-in. **Disconnect** only removes Antigravity from the app. To sign out of Antigravity itself, run `agy logout` in a terminal.
- You can make it the default for new chats. Chats from your phone and the CLI can't use it, so you then also choose a model under **Everything else uses**.
- A model that comes with several thinking levels is listed once. Pick the level under **Thinking**.

<span class="legacy-anchor" id="what-the-window-offers"></span>

## Start your first session {#first-session}

1. Choose a folder as the workspace. If you skip this, the app uses a dated folder, `~/.core-ai/workspaces/<date>`.
2. Select **New chat** (<kbd>⌘N</kbd> or <kbd>Ctrl+N</kbd>) and describe the task.
3. When the agent needs your permission, an approval bar appears in the conversation and shows what it wants to do (and notifies you if the window is in the background). You can allow it once, for this session (allowing file edits covers both creating and editing files for the session, while sensitive workspace config files still ask), or always, or deny it. Subagents ask as well, even after the reply has ended; the bar names the subagent, and several requests are shown one after another. When you deny a subagent, or nobody answers within 5 minutes, it skips that action, finishes the rest and says what it left out; denying the main agent (or letting it time out) ends the reply and explains why.

Expand **Thinking** and **Tool use** at the top of a reply to see each tool call with its arguments, duration and result.

::: tip Workspace trust
If a folder contains `.core-ai` settings, the app asks whether you trust it. Those settings can make the agent run commands, so only trust folders you control.
:::

## Control permissions {#permissions}

**Permissions**, below the message box, decides which actions stop and ask you:

| Option | Effect |
| --- | --- |
| **Ask** | Every action that needs permission asks first |
| **Workspace auto** | Files in the workspace can be edited directly. Running commands, writing files elsewhere and changing sensitive workspace config files (`.core-ai/tool-permissions.json` and `.core-ai/hooks.json`) still ask first |
| **Full access** | Everything runs directly. Use it only for tasks you fully trust |

Start with **Ask**, then move to **Workspace auto** once you know how it behaves.

## Side panel {#side-panel}

Select the panel button at the top right to open **Changes**, **Browser**, **Files** or **Terminal** next to the conversation. Each one is a tab; select **+** to open another. Every session remembers its own tabs.

### Review changes {#changes}

**Changes** has two views:

- **Uncommitted**: everything in the current folder that is not committed to git yet, including your own edits.
- **This chat**: the files the agent edited in this session with its file tools, even after they are committed. Files changed by shell commands are not listed here; find them under Uncommitted.

In a folder that is not a git repository, This chat is shown first. The panel only shows changes and cannot undo them.

### Browse files {#files}

**Files** lists the current folder. Find files by name, and preview code, Markdown and images. **Mention in chat** above the preview adds the file's path to your message. Files are read-only here.

A chat link to a file inside the current folder — `file:///…`, a full path or a relative path — opens that file here too; a line suffix such as `#L120` opens the same file.

### Use the terminal {#terminal}

**Terminal** opens your own shell in the current folder. Commands keep running when you switch tabs or sessions, or close the panel. They end when you close the terminal's tab or quit the app.

The terminal is yours: the agent cannot see it. Copy output into the conversation when you want help with it.

## Use the browser {#browser}

Select **Browser** in the side panel to open the embedded browser. It is real Chromium with multiple tabs, and you can sign in to websites. The agent works on the page you see, and you can take over at any time.

A web link in a local conversation opens there too, in a new tab. Hold <kbd>⌘</kbd> (<kbd>Ctrl</kbd> on Windows and Linux) while you click to open it in your default browser, for example when you are already signed in to the site there. To use your default browser every time, set **Settings → General → Open chat links in** to **Default browser**. Links in Cloud conversations always open in your default browser.

## View artifacts {#artifacts}

When the agent hands you a file as a result, the **Artifacts** panel opens on the right. You can preview Markdown, images and video, or show a file in your file manager.

![Artifacts panel previewing a SUMMARY.md the agent created](../imgs/desktop/desktop-artifacts.png)

Earlier artifacts are listed on the side panel's start page. Select **+** to see it. If a file you want isn't there, tell the agent to "submit SUMMARY.md as an artifact".

When you are signed in to Server, agents can also generate images and video. They are saved in `.core-ai/media/` in the workspace.

## Follow the trajectory {#trajectory}

To see what the agent did in what order, which step was slow and which one failed, select **Trajectory** next to the session title. Every input, model reply, tool call and subagent call has its own line. Select a line to see its full arguments and result.

- **Duration** scales the timeline at the top by time. Waiting for your approval is shown hatched.
- **Turns**, **Calls** and **Subcalls** fold that level. Select **N failed** to go to the next failed step.
- Model times marked `≈` are inferred from the pauses around a reply and are not exact.

Only local sessions have a trajectory for now.

## Schedule tasks {#scheduled-tasks}

Say when and what in the conversation, for example "every weekday at 9, summarize yesterday's build results". Find existing tasks under **Library → Scheduled tasks**.

By default, tasks run while the app is open. To keep them running after you close the window, turn on **Run in background to execute scheduled tasks** in **Settings → General**.

## Work in native apps {#computer-use}

Computer use lets the agent take screenshots, click and type, which helps with software that has no command line or web version. It is off by default. Turn it on in **Settings → MCP & Tools → Computer use**. Until you do, the model does not know the ability exists.

## Receive chat messages {#im-channels}

Connect QQ, WeChat, Telegram, DingTalk or Discord in **Settings → Channels & Tasks**. This relies on the OCG service running on your machine. See [Skills](/en/skills) for how to install it.

When a task sent from your phone stops at an action that needs approval before it has replied, the chat says so after a few seconds. You approve it on the computer; without an answer it is denied after a few minutes. The message does not say what the action is. Requests from background subagents after the reply appear only on the computer.

## Check your usage {#usage}

Open **Library → Usage** to see the tokens, requests, success rate and estimated cost.

- **This computer**: every session on this machine, including the ones you ran with the CLI. Split it by project. The latest requests show their status and duration; click one to open its session.
  **Models by source** lists every model under the source that served it: each core-ai connection, plus Claude Code, Codex and Antigravity on this machine. Those three are read from their local session records, model names and token counts only.
- **Cloud account**: the usage Server recorded for your account, per day and per model. Requires signing in.

**Plans** at the top shows what is left of your Claude Code, Codex and Antigravity subscriptions and when they reset, for each tool you are signed in to. It is hidden when there is none. The numbers come from those tools' own command lines. The desktop app doesn't read their credentials.

Local sessions that use a Server model appear in both, so don't add the two together. Cost is estimated from model prices and is not a bill. Requests on a ChatGPT plan or in Antigravity are counted in tokens only.

## Add capabilities {#extend}

Skills, Hub, Plugins and Memory are under **Library** at the bottom of the sidebar.

| Where | What for |
| --- | --- |
| **Skills** | View and manage skills. Built-in skills work without signing in |
| **Hub** | Browse the tools, agents and skills you can use on Server |
| **Plugins** | Install plugins that add pages and tools |
| **Memory** | See the preferences and project knowledge the agent has saved |
| **Settings → MCP & Tools** | Add MCP servers to the current workspace |

## Shortcuts and appearance {#shortcuts}

| Action | macOS | Windows |
| --- | --- | --- |
| New chat | <kbd>⌘N</kbd> | <kbd>Ctrl+N</kbd> |
| Search and commands | <kbd>⌘K</kbd> | <kbd>Ctrl+K</kbd> |
| Show or hide the sidebar | <kbd>⌘B</kbd> | <kbd>Ctrl+B</kbd> |
| Open settings | <kbd>⌘,</kbd> | <kbd>Ctrl+,</kbd> |
| Open or close Changes | <kbd>⇧⌘D</kbd> | <kbd>Ctrl+Shift+D</kbd> |
| Open or close Browser | <kbd>⇧⌘B</kbd> | <kbd>Ctrl+Shift+B</kbd> |
| Open or close Files | <kbd>⇧⌘F</kbd> | <kbd>Ctrl+Shift+F</kbd> |
| Open or close Terminal | <kbd>⌘J</kbd> | <kbd>Ctrl+J</kbd> |

While the cursor is in a terminal, <kbd>Ctrl</kbd> combinations go to the shell. <kbd>Ctrl+K</kbd>, for example, does not open search.

**Settings → Appearance** has eight themes. You can also follow the system setting or add a background image to conversations.

## Update and quit {#updates}

By default, the app downloads new versions in the background and asks before installing. If you choose to install later, use **Settings → About & Diagnostics**.

The first time you open the app after an update, a **What’s new** card lists what changed. If you skipped versions, it covers those too. Notes for earlier versions are in **Settings → About & Diagnostics**.

Closing the window leaves the app running in the system tray. Use the tray menu to quit.

### Continue unfinished sessions after a restart {#continue-after-restart}

Sessions still running when you quit, update, crash or reboot carry on by themselves the next time you open the app. You don't have to open them first. The conversation shows **Continued after restart**; click it to see what the agent was told.

- Only interrupted sessions continue. Sessions you stopped, sessions that finished, and sessions interrupted more than a day ago don't.
- A command that was running at that moment is not replayed. The agent is told its outcome is unknown and checks the current state first.
- Actions that need your approval ask again. If the session isn't on screen, a notice at the top right of the window opens it.
- Tasks sent from your phone are not part of this: the message channel delivers them again and they run again. A message that is too old for the desktop to run is not continued.

To turn this off, use **Settings → General → Continue interrupted sessions**. To continue a session yourself, open it and click **Continue**.

<span class="legacy-anchor" id="relationship-to-the-cli"></span>

## Use it with the CLI {#with-cli}

The desktop app and the CLI share sessions, sign-in and model settings. Continue a desktop session in the terminal:

```sh
cd <the same workspace>
core-ai-cli --continue
```

It works the other way too: sessions you start in the CLI appear in the desktop list.

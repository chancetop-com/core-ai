# Desktop changelog

What the app shows people about each release: the card after an update, the card before one, and
**Settings → About & Diagnostics**. The release workflow also puts the section on the GitHub release.

Write for the people who use the app: what they can do now, or what no longer goes wrong. Leave out
refactors, tests and CI. Collect notes under `## Unreleased`; when bumping `VERSION`, rename that
heading to `## <version> (<yyyy-mm-dd>)`. A release without a section fails its checks.

## Unreleased

- **Links to files in your folder now open.** A chat link to a file inside the open folder — written as `file:///…`, a full path or a relative path — opens the file in the side panel's read-only Files view instead of doing nothing when you click it. Links with a line suffix, such as `labor.py#L651-L685`, open the same file.

## 0.1.144 (2026-12-31)

- **Chats that come in from WeChat, QQ and other channels now just dispatch the work.** A new channel chat talks to a dispatcher that finds or starts a worker session, hands over the task, can watch it and schedule follow-ups — it no longer runs long tasks itself, so the chat gets an acknowledgement right away instead of timing out. The worker's answer is sent back to the same chat when it finishes, and the worker session appears in the session list where you can open it.
- **Channel routing bindings can pick the agent.** Each binding takes an optional agent name for new chats: leave it blank for the default `dispatcher`, or set `default` for the previous full-capability assistant. Chats already mapped to a channel keep their current role.
- The bundled engine is updated to 2.0.127, with steadier prompt caching across turns, recovery when a reply is cut off at the length limit, a cheaper context cleanup for long chats, and background shell processes the agent can start and leave running.

## 0.1.143 (2026-12-31)

- **Generated and submitted images show up right in the chat.** You no longer have to open the side panel to see a picture the agent produced or named in its reply — an inline preview card appears under the message, and non-image artifacts show as a clickable card to open in the panel.
- **Zoom and pan images to inspect details.** In the side panel, Files panel, or full-window viewer, use the mouse wheel, double-click, or the zoom toolbar (up to 800%) and drag to pan around.
- **Copy and save images directly.** Right-click any image in the chat, side panel, Files panel, or full-window viewer to copy the picture itself, save it as a file, copy its path, reveal it in your folder, or open it in your default app. The side panel header and inline cards also include one-click Copy image and Save buttons.

## 0.1.142 (2026-12-31)

- **Approvals alert you when core-ai is in the background.** When a tool waits for your permission while the window is unfocused, minimized or hidden, core-ai sends a system notification and flashes the taskbar (or bounces the Dock icon); click the notification to jump straight to that chat.
- **Session file-edit approvals stay with the chat.** Allowing file edits for a session now covers both creating and editing files and survives idle pauses, while sensitive `.core-ai/tool-permissions.json` and `.core-ai/hooks.json` files still ask every time.
- **Approval timeouts and denials tell you what happened.** Instead of showing a plain "Cancelled", the chat now explains that an approval timed out or was denied, keeps the turn saved, and lets the agent know why it stopped when you continue.
- **Image edits go straight to the image model.** Multi-image and region edits try a direct image edit first instead of spending minutes writing pixel-masking scripts.
- **A system notification tells you when a chat finishes while you are in another app.** When the window is in the background, minimized or in the tray, a finished or failed turn in any chat is announced by your system's notifications; click it to bring core-ai back and open that chat. Turn it off under Settings → General → System notifications.
- **Paste pictures and files into Cloud chats.** Screenshots, and files copied in Finder or Explorer, are attached when you paste them into the message box. Local chats, which only took pictures, take any file now, too; for a folder they get its path.
- **Cloud agents see the pictures you attach.** Small ones, such as a screenshot of part of the screen, got lost on the way, and an agent with a sandbox never got the original files to work on. This part needs the server to be updated.
- **A picture sent without words is still there after the answer.** In Cloud chats it turned into a web address at that moment. When you open a chat again later, its pictures are still shown as addresses.
- **A message sent right after an answer no longer disappears.** This could happen in Cloud chats until the next answer was there.
- When sending fails in a Cloud chat, your files are back in the message box, also when you have pasted more meanwhile. Two files with the same name both reach the agent.
- Cells copied from Excel and words copied from Word are pasted as text. Local chats used to attach a picture of them instead.
- Files you attached to a local chat can still be opened by the agent after a week. A message waits until its files have been copied, and takes up to 20.

## 0.1.141 (2026-12-30)

- **The agent can look at pictures in chats that use your server's models.** When the chat's model can't see images itself, the agent asks another model to describe the screenshot or image file. That step always failed with a "not found" error, so the agent carried on without having seen the picture.

## 0.1.140 (2026-12-29)

- **Web search keeps working when its first source is busy.** The agent used to get a "rate limit" notice instead of results and often gave up. Now the search goes on with Bing.
- **When a reply is cut off, the message no longer guesses that the server is restarting.** If your connection was too slow to keep up, it says so and asks you to send the message again. This part, and far fewer cut-off replies on slow connections, also needs the server to be updated.

## 0.1.139 (2026-12-28)

- **Switch to any model in the middle of a chat, Antigravity included.** Models used to be greyed out as "new chats only" once a chat had begun. Now the chat goes on with whichever you pick, and the new model knows what was said so far.
- **A new model menu.** One button below the message box shows the model and how much it thinks. The models you used recently come first, the rest are listed by source, and you can type to search all of them. Antigravity's models are listed once, with their level under Thinking.
- **Menus are readable in dark themes on Windows.** Lists such as the one for projects showed light text on white.
- **Links in a chat open next to it.** Selecting a link opens the page in a new tab of the side panel's browser, so you can read it beside the conversation. ⌘-click (Ctrl+click on Windows and Linux) opens it in your default browser instead. To always use that one, change Settings → General → Open chat links in.
- **An empty default project no longer takes up room in the sidebar.** Today's default project is listed while you are in it and once it has a conversation. You can always pick it from the project menu below the message box.
- **Conversations from your code editor show up as they happened.** Undone messages stay gone, and stopped or failed replies, tool calls, times and token use are shown like in any other session. This needs the new CLI in the editor.
- Going on with an older conversation from the editor no longer shows your new questions twice.
- **Undo after a stopped reply takes back that message.** Undoing twice used to hide the finished answer before it, although the model still remembered it.

## 0.1.138 (2026-12-26)

- **Choose the model new chats start with.** Settings → Models & Gateway → Default model lists every model you have connected, Antigravity included. When you switch models in a new chat, "Use for new chats" does the same in one click.
- **Thinking goes with the model.** Each model lists the levels it takes and remembers the one you picked. A change applies right away; it used to restart the engine, which could cut off other chats of the project.
- **Tidy up your projects.** The "…" next to a project pins it to the top of the list or removes it. Pinned projects stay however many others you open. Removing deletes nothing: open the folder again and its conversations are back. Today's default project is always listed.
- **Archive conversations.** Archive in a conversation's "…" menu takes it out of the list; it moves to Archived below your projects, where you can read, restore or delete it. It comes back by itself when it starts working again.
- **WeChat, QQ and other chat apps say when an approval is waiting.** If a task you sent from your phone stops at an action that needs your approval, the chat tells you to answer it on the computer instead of going quiet.
- When a task from a chat app is cancelled or its action is denied, the chat says so. It could receive the answer to an earlier message instead, or nothing.
- Conversations of projects that aren't open now have the same "…" menu, so you can pin, rename, archive or delete them without opening the project first.
- Renaming a pinned conversation now also renames it in the Pinned section.
- What was called "Thinking: off" is now "default": it leaves the choice to the model and never turned thinking off.
- A chat always runs on the model shown below the message box. If that model can't be used, you are told before anything is sent.
- In the default project you can pick a model and how much it thinks before the first message of the day.
- An Antigravity chat no longer offers "Use default", which it had to refuse.
- Settings → Models & Gateway → Add provider no longer squashes its fields in a low window, and the arrow of a menu no longer disappears under the pointer.
- The agent no longer keeps asking whether a video is finished. The chat goes on by itself when the video is ready.

## 0.1.137 (2026-12-26)

- **Chats on a ChatGPT plan work again.** They waited for minutes and then failed with "invalid sse response".
- **Chat in Antigravity.** With Google's Antigravity CLI (agy) installed, connect it under Settings → Models & Gateway and pick one of its models in a new chat. Antigravity does the work on your Google plan, and you approve its commands and edits here.
- A session that continues after a restart is told which command was cut off and which background commands may still be running, so it checks before running them again. A message you sent just before the restart stays in the chat.
- **Denying one action no longer ends a subagent.** It skips that action, finishes the rest of its task and says what it left out. The same goes for a request nobody answers. Denying the main agent still ends the reply.
- **Server certificates are now checked**, so your keys only go to a server that can prove its identity. If your model gateway uses a self-signed certificate, connections fail until you add its host name to `~/.core-ai/agent.properties`, for example `tls.insecure.hosts=llm.internal`. Servers you signed in to with `--insecure` keep working.
- Each conversation keeps the model you picked for it after the app restarts.
- Long error messages wrap instead of making the chat scroll sideways.
- Fixed a rare error when stopping a reply.
- Signing in through the browser is protected against other pages interfering with it.

## 0.1.136 (2026-12-26)

- **Use your ChatGPT plan.** Sign in under Settings → Models & Gateway → Continue with ChatGPT, and its models appear in the model menu. Chats with them count towards your plan instead of an API bill.
- The model menu lists the models of every connection, so you can switch between them without going to Settings.
- **Approvals from subagents no longer get lost.** When several subagents ask at once, or ask after the reply has ended, every request stays until you answer it. The approval bar names the subagent and shows how many are waiting.
- When a session that isn't on screen needs approval, the notice at the top right also counts requests from its subagents.
- A refused command no longer keeps spinning in the conversation, and reopening a session no longer shows an extra "tool" row.

## 0.1.135 (2026-12-26)

- **Sessions continue after a restart.** Conversations that were still working when you quit, updated or restarted carry on by themselves the next time the app opens.
- Agents now ask for approval in cases that used to slip through, such as some shell commands, web requests and changes to the permission file.
- **What's new.** After an update the app shows what changed. The full history is in Settings → About & Diagnostics.

## 0.1.134 (2026-12-26)

- **Changes, Files and Terminal panels** in the side pane: review what changed in the project, browse its files, and run commands next to the conversation.
- The Usage page shows plan quotas only for tools you are signed in to with a plan.

## 0.1.133 (2026-12-25)

- **Trajectory tab.** Follow a local conversation step by step, with a timeline and the details of each step.
- The chat window opens right away instead of waiting for the engine to start.
- Fixed the black screen on macOS after closing a full-screen window.

## 0.1.132 (2026-12-25)

- Agents ask before actions that affect the outside world, and treat instructions found in web pages and files as content, not as commands.

## 0.1.131 (2026-12-25)

- Videos in Cloud conversations play right in the chat.

## 0.1.130 (2026-12-25)

- The side pane has tabs and a launcher for its tools.
- Updates no longer interrupt you: a small card tells you when one is ready, and you choose when to restart.
- Smoother sidebar animations.

## 0.1.129 (2026-12-25)

- **Usage page.** See token usage per model, for local sessions and Cloud, along with your Claude, Codex and Antigravity plan quotas.
- Tables, code blocks and headings in replies are easier to read.
- The app recovers when an update fails to install, and quitting in the middle of an update no longer loses it.

## 0.1.128 (2026-12-25)

- **Local and Cloud** are now the two top-level sections of the sidebar.
- Refreshed typography, composer and side pane, plus a switch for the frosted-glass effect.
- A Christmas theme for the season.
- Fixed a crash while the engine shuts down, and window buttons overlapping the sidebar on macOS.

## 0.1.127 (2026-12-25)

- **Eight themes**, and Settings sorted into groups.
- A new sidebar with pinned conversations and several projects side by side.
- **Command palette** (Cmd/Ctrl+K) to jump to conversations, panels and settings.
- Fork a conversation to try another direction, and drag the edges of panels to resize them.

## 0.1.126 (2026-12-25)

- The macOS app is signed and notarized, and updates itself in place.
- Fixes for sidebar navigation, Cloud chat, sign-in and side panels.

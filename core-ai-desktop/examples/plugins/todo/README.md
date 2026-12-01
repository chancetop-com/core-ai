# Todo

A local-first todo manager plugin for the core-ai desktop app. All lists and tasks are stored locally
in desktop `plugin.storage` (user-scoped and shared across workspaces) so it works completely offline
without signing in to `core-ai-server`.

> **Separate from My Home:** This plugin maintains its own local todo lists in `plugin.storage` and
> does **not** sync with or modify the server-backed todo list in the `My Home` (`core-ai.home`)
> plugin.

## Install

1. Open **Plugins → Install folder** in the desktop app and select this `todo` folder.
2. Enable the **Todo** plugin (`core-ai.todo`).
3. Grant the two required capabilities:
   - `ui.pages` — renders the plugin page in an isolated view.
   - `plugin.storage` — persists lists and todo items locally with the plugin install.

## Features

- **Lists**: starts with a default `Inbox` list; create up to 20 lists, rename lists in place, delete
  lists with in-page confirmation, and persist the active list across opens. The last remaining list
  cannot be deleted.
- **Quick add**: create todos with a required title (up to 200 characters), priority (`high`,
  `normal`, `low`), and optional due date (`YYYY-MM-DD`).
- **Task management**: toggle complete/reopen, collapse or expand the `Completed (n)` section, edit
  title/description (up to 2,000 characters)/priority/due date inline, delete individual items, or
  clear all completed items in the active list (with in-page confirmation).
- **Search & filters**: case-insensitive search across titles and descriptions combined with status
  (`All` / `Open` / `Done`) and priority (`All` / `High` / `Normal` / `Low`) filters.
- **Ordering**: open items sort by priority (`high` → `normal` → `low`), then soonest due date
  (items without a due date last), then creation time; completed items sort newest completion first.
- **Keyboard & responsive UI**: `Enter` submits quick add and inline saves, `Escape` cancels inline
  editing, light/dark themes follow the desktop setting, and narrow panels collapse the list rail
  into a compact top bar.

## Storage schema and limits

Data is persisted solely through `window.coreaiPlugin.storage` using versioned JSON keys:

- `todo.state.v1` — list metadata and `activeListId`:

  ```json
  {
    "version": 1,
    "activeListId": "l-...",
    "lists": [
      { "id": "l-...", "name": "Inbox", "createdAt": "2026-01-01T00:00:00.000Z" }
    ]
  }
  ```

- `todo.items.v1.<listId>` — items belonging to a single list:

  ```json
  {
    "version": 1,
    "items": [
      {
        "id": "t-...",
        "title": "...",
        "description": "...",
        "priority": "low|normal|high",
        "dueDate": "YYYY-MM-DD|null",
        "completed": false,
        "createdAt": "2026-01-01T00:00:00.000Z",
        "updatedAt": "2026-01-01T00:00:00.000Z",
        "completedAt": null
      }
    ]
  }
  ```

Client-side and host limits:

- Up to **20 lists** (list names ≤ 40 characters) and **300 items per list**.
- Todo titles ≤ 200 characters; descriptions ≤ 2,000 characters.
- Each storage value is checked to be ≤ **64 KiB** (UTF-8 bytes) before writing (matching the
  desktop `plugin.storage` limit of 200 keys and 64 KiB per value).
- Corrupt stored JSON is never overwritten silently; the page enters a recovery state with an
  explicit **Reset local data** action.

## Security and isolation

- Runs in an isolated `WebContentsView` with no Node integration and a strict CSP (`connect-src 'none'`).
- Makes **no network requests**, **no server calls**, and uses **no external assets or dependencies**.
- Talks only to `window.coreaiPlugin.context()` and `window.coreaiPlugin.storage`.

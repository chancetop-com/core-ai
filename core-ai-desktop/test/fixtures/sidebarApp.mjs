// Shared by the sidebar smokes: projects with conversations in a throwaway home, and the clicks a person makes there.
import assert from 'node:assert/strict';
import { chmodSync, mkdirSync, readFileSync, utimesSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { launch, throwawayHome, until } from './desktopApp.mjs';

const realEngine = process.env.SMOKE_ENGINE ?? null;
// The engine finds its home through user.home, not $HOME. Only the JVM launcher script takes JAVA_OPTS: the native
// binary would work in the ~/.core-ai of whoever runs this test.
if (realEngine) assert.equal(readFileSync(realEngine).subarray(0, 2).toString(), '#!', 'SMOKE_ENGINE has to be the JVM launcher script');

/** `projects` maps a folder inside the home to its conversations, oldest first; `slow` holds engine start delays. */
export async function openSidebar({ projects, open, tasks = [], slow = {}, scripted = false }) {
  const home = throwawayHome();
  const sessionsBase = path.join(home, '.core-ai', 'sessions');
  const at = (name) => path.join(home, name);
  const sessionFile = (project, title) => path.join(sessionsBase, path.basename(project), `${title.replaceAll(' ', '-')}.data`);
  let clock = Date.now() / 1000 - 100_000;
  for (const [name, titles] of Object.entries(projects)) {
    const workspace = at(name);
    const id = `id-${path.basename(name)}`;
    const dir = path.join(sessionsBase, path.basename(name));
    mkdirSync(path.join(workspace, '.core-ai'), { recursive: true });
    mkdirSync(dir, { recursive: true });
    writeFileSync(path.join(workspace, '.core-ai', 'workspace.id'), id);
    writeFileSync(path.join(dir, 'owner.json'), JSON.stringify({ id, lastPath: workspace }));
    if (slow[name]) writeFileSync(path.join(workspace, '.slow'), String(slow[name]));
    for (const title of titles) {
      writeFileSync(sessionFile(name, title), JSON.stringify({ messages: [{ role: 'user', content: [{ type: 'TEXT', text: title }] }] }));
      clock += 60;
      utimesSync(sessionFile(name, title), clock, clock);
    }
  }
  writeFileSync(path.join(home, '.core-ai', 'schedules.json'), JSON.stringify(tasks.map((task) => (
    { enabled: true, cronExpression: '0 3 * * *', timezone: 'UTC', ...task, workspace: at(task.workspace) }))));
  writeFileSync(path.join(home, '.core-ai', 'llm-providers.json'), JSON.stringify({
    version: 2, default: 'mock', serverModel: null,
    profiles: [{ id: 'mock', protocol: 'openai-compatible', label: 'Mock', baseUrl: 'http://127.0.0.1:9', apiKey: 'sk-test', models: ['mock'], defaultModel: 'mock', reasoningLevels: [], reasoningEffortMap: {}, legacyAliases: [] }],
  }));
  const engine = path.join(home, 'sessions-engine.sh');
  writeFileSync(engine, `#!/bin/sh
case "$*" in *--help*) echo "Usage: core-ai-cli app-server"; exit 0;; esac
exec "${process.execPath}" "${fileURLToPath(new URL('./sessions-engine.mjs', import.meta.url))}" "$@"
`);
  chmodSync(engine, 0o755);

  const app = await launch({
    home,
    settings: { workspaces: Object.keys(projects).map(at), lastWorkspace: at(open) },
    enginePath: scripted ? engine : realEngine ?? engine,
    env: { JAVA_OPTS: `-Duser.home=${home}` },
  });
  const { run, text } = app;
  await run("window.__confirms = []; window.confirm = (message) => { window.__confirms.push(message); return window.__refuse !== true; }; undefined");

  /** Opens the "…" menu of a row, takes a choice if there is one, and returns what the menu offered. */
  const openMenu = (rowSelector, label, choice = null) => run(`(() => {
    const row = [...document.querySelectorAll(${JSON.stringify(rowSelector)})].find((item) => item.innerText.trim() === ${JSON.stringify(label)});
    if (!row) throw new Error('no row: ' + ${JSON.stringify(label)});
    const more = row.querySelector('.session-more');
    if (!more) return null;
    more.click();
    const items = [...document.querySelectorAll('.session-menu-item')];
    const offered = items.map((item) => item.innerText.trim());
    const choice = ${JSON.stringify(choice)};
    if (choice) items[offered.indexOf(choice)].click();
    return offered;
  })()`);
  const same = (actual, expected) => JSON.stringify(actual) === JSON.stringify(expected);
  return {
    ...app,
    at, sessionFile, sessionsBase,
    realEngine: scripted ? null : realEngine,
    /** The app rewrites this file in place, so a read can meet a half-written one. */
    settings: () => until(() => JSON.parse(readFileSync(path.join(home, 'user-data', 'settings.json'), 'utf8')), 'the settings file'),
    projects: () => text('.projects-tree .project-group:not(.archived-group) .project-folder-name'),
    rowsOf: (name) => run(`(() => {
      const group = [...document.querySelectorAll('.project-group')].find((item) => item.querySelector('.project-folder-name').textContent.startsWith(${JSON.stringify(name)}));
      return group ? [...group.querySelectorAll('.session-title')].map((node) => node.textContent) : null;
    })()`),
    projectMenu: (name, choice) => openMenu('.project-folder-line', name, choice),
    sessionMenu: (title, choice) => openMenu('.session-sub-row', title, choice),
    clickRow: (selector, label) => run(`[...document.querySelectorAll(${JSON.stringify(selector)})].find((item) => item.innerText.trim() === ${JSON.stringify(label)}).click()`),
    rename: async (title, next) => {
      await openMenu('.session-sub-row', title, 'Rename');
      await run(`(() => {
        const input = document.querySelector('.session-rename-input');
        input.value = ${JSON.stringify(next)};
        input.dispatchEvent(new Event('input', { bubbles: true }));
        input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
      })()`);
    },
    /** Sends a message in the chat on screen. */
    say: (message) => run(`(() => {
      const input = document.querySelector('#content .chat textarea');
      input.focus();
      input.value = ${JSON.stringify(message)};
      input.dispatchEvent(new Event('input', { bubbles: true }));
      input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    })()`),
    confirms: () => run('window.__confirms.splice(0)'),
    toastText: () => run("document.getElementById('toast')?.innerText.replace(/\\s+/g, ' ') ?? ''"),
    heading: () => run("document.querySelector('.hero-title') ? '' : document.querySelector('.chat-title, .chat-header-title')?.textContent ?? '?'"),
    // Starting a real engine for another project takes its time on a busy machine.
    settles: (probe, expected, what) => until(async () => same(await probe(), expected), what, realEngine && !scripted ? 40_000 : 10_000)
      .catch(async () => assert.deepEqual(await probe(), expected, what)),
  };
}

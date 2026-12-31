// End-to-end smoke for OS system notifications: the built app on a scripted engine, taking the
// real Electron Notification path (nothing stubbed). A finished or failed turn while the window
// is in the background or hidden in the tray must produce a real Windows toast. The test reads
// the toast back from the Windows notification platform database (wpndatabase.db) and checks
// Electron reported it as shown. Nothing may appear while the window is focused, for a cancelled
// or repeated turn, or when the Settings switch is off.
// Run with: npm run build && node test/systemNotifications.smoke.mjs
// Windows only: the OS toast is verified in %LOCALAPPDATA%\Microsoft\Windows\Notifications\wpndatabase.db.
import assert from 'node:assert/strict';
import { chmodSync, copyFileSync, existsSync, mkdirSync, readFileSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { launch, sleep, throwawayHome, until } from './fixtures/desktopApp.mjs';

if (process.platform !== 'win32') {
  console.log('skipped: OS toast verification is Windows only');
  process.exit(0);
}

const runId = Date.now().toString(36);
const home = throwawayHome();
const workspace = path.join(home, 'project');
const sessionsDir = path.join(home, '.core-ai', 'sessions', path.basename(workspace));
const probeDir = path.join(home, 'notify-probe');
const eventsFile = path.join(probeDir, 'events.jsonl');
const commandFile = path.join(probeDir, 'command.txt');
const stateFile = path.join(probeDir, 'window.json');
const settingsFile = path.join(home, 'user-data', 'settings.json');
const notificationsDb = path.join(process.env.LOCALAPPDATA ?? '', 'Microsoft', 'Windows', 'Notifications', 'wpndatabase.db');

const title1 = `Finish build ${runId}`;
const title2 = `Refactor auth ${runId}`;
mkdirSync(path.join(workspace, '.core-ai'), { recursive: true });
mkdirSync(sessionsDir, { recursive: true });
mkdirSync(probeDir, { recursive: true });
writeFileSync(path.join(workspace, '.core-ai', 'workspace.id'), 'notify-id');
writeFileSync(path.join(sessionsDir, 'owner.json'), JSON.stringify({ id: 'notify-id', lastPath: workspace }));
let clock = Date.now() - 20_000;
for (const [sessionId, title] of [['s1', title1], ['s2', title2]]) {
  const file = path.join(sessionsDir, `${sessionId}.data`);
  writeFileSync(file, JSON.stringify({ messages: [{ role: 'user', content: [{ type: 'TEXT', text: title }] }] }));
  clock += 5_000;
  utimesSync(file, clock / 1000, clock / 1000);
}

// Runs in the app's main process. It never replaces Notification: show() still shows the real OS
// toast, the wrapper only records the call and the events Electron reports back from the OS.
// The command channel drives the window (focus, another window taking focus, hiding in the tray).
const mainScript = path.join(home, 'notify-probe-main.cjs');
writeFileSync(mainScript, `
const { BrowserWindow, Notification } = require('electron');
const fs = require('node:fs');
const path = require('node:path');
const dir = ${JSON.stringify(probeDir)};
const eventsFile = path.join(dir, 'events.jsonl');
const commandFile = path.join(dir, 'command.txt');
const stateFile = path.join(dir, 'window.json');
const record = (entry) => fs.appendFileSync(eventsFile, JSON.stringify({ ...entry, runId: ${JSON.stringify(runId)} }) + '\\n');
const originalShow = Notification.prototype.show;
const shownNotifications = [];
Notification.prototype.show = function () {
  record({ kind: 'show-called', title: this.title, body: this.body });
  this.on('show', () => record({ kind: 'shown', title: this.title }));
  this.on('failed', (_event, error) => record({ kind: 'failed', title: this.title, error: String(error) }));
  this.on('close', () => record({ kind: 'closed', title: this.title }));
  this.on('click', () => record({ kind: 'clicked', title: this.title }));
  shownNotifications.push(this);
  return originalShow.call(this);
};
const appWindow = () => BrowserWindow.getAllWindows().find((candidate) => candidate.webContents.getURL().endsWith('/renderer/index.html'))
  ?? BrowserWindow.getAllWindows()[0];
// Switching to another app is simulated with a second window of this process that takes the focus.
let otherWindow = null;
const snapshot = () => {
  const win = appWindow();
  return win
    ? { focused: win.isFocused(), visible: win.isVisible(), minimized: win.isMinimized() }
    : { focused: false, visible: false, minimized: false };
};
let lastCommand = null;
setInterval(() => {
  let command = null;
  if (fs.existsSync(commandFile)) {
    command = fs.readFileSync(commandFile, 'utf8').trim();
    fs.rmSync(commandFile, { force: true });
  }
  const win = appWindow();
  if (command && win) {
    lastCommand = command;
    if (command === 'focus') {
      if (win.isMinimized()) win.restore();
      win.show();
      win.focus();
    } else if (command === 'blur') {
      if (!otherWindow || otherWindow.isDestroyed()) {
        otherWindow = new BrowserWindow({ width: 240, height: 120, show: true, title: 'other app' });
      }
      otherWindow.show();
      otherWindow.focus();
    } else if (command === 'hide') {
      win.hide();
    } else if (command === 'show') {
      win.show();
    } else if (command === 'click') {
      const next = shownNotifications.pop();
      if (next) {
        record({ kind: 'click-injected', title: next.title });
        next.emit('click');
      }
    }
  }
  fs.writeFileSync(stateFile, JSON.stringify({ ...snapshot(), command: lastCommand }));
}, 30);
`);

const engineJs = path.join(home, 'notify-engine.mjs');
writeFileSync(engineJs, `
import readline from 'node:readline';
if (process.argv.includes('--help')) {
  console.log('Usage: core-ai-cli app-server');
  process.exit(0);
}
const send = (frame) => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...frame }) + '\\n');
const sessions = [
  { sessionId: 's1', title: ${JSON.stringify(title1)}, status: 'idle', updatedAt: new Date().toISOString() },
  { sessionId: 's2', title: ${JSON.stringify(title2)}, status: 'idle', updatedAt: new Date().toISOString() },
];
readline.createInterface({ input: process.stdin }).on('line', (line) => {
  const { id, method, params } = JSON.parse(line);
  switch (method) {
    case 'initialize':
      send({ id, result: {
        protocolVersion: '1.0', engineVersion: 'fake', capabilities: ['transcript'],
        trustState: { state: 'trusted', key: 'k', workspaceKey: 'k', fingerprint: 'f', hasExecutableInputs: false, reason: null, engineRestricted: false },
      } });
      send({ method: 'engine/ready', params: {} });
      return;
    case 'session/list': send({ id, result: { sessions } }); return;
    case 'session/resume': send({ id, result: { sessionId: params?.sessionId, status: 'idle' } }); return;
    case 'session/records': send({ id, result: { records: [], total_turns: 0, max_seq: 0, next_before_seq: null, source: 'transcript' } }); return;
    case 'model/list': send({ id, result: { models: [], connections: [] } }); return;
    case 'artifacts/list': send({ id, result: { files: [] } }); return;
    case 'test/emitTurn':
      send({ method: 'session/event', params: { sessionId: params.sessionId, event: params.event } });
      send({ id, result: {} });
      return;
    case 'shutdown':
      send({ id, result: {} });
      setTimeout(() => process.exit(0), 10);
      return;
    default: send({ id, result: {} });
  }
});
`);
const engineWrapper = path.join(home, process.platform === 'win32' ? 'notify-engine.cmd' : 'notify-engine.sh');
writeFileSync(engineWrapper, process.platform === 'win32'
  ? `@echo off\r\n"${process.execPath}" "${engineJs}" %*\r\n`
  : `#!/bin/sh\nexec "${process.execPath}" "${engineJs}" "$@"\n`);
if (process.platform !== 'win32') chmodSync(engineWrapper, 0o755);

/** Reads the notifications Windows recorded for the toast, from a throwaway copy of its database. */
function readWindowsToasts() {
  if (!existsSync(notificationsDb)) throw new Error(`Windows notification database not found: ${notificationsDb}`);
  const scratch = path.join(home, `wpndb-${Date.now()}-${Math.random().toString(36).slice(2)}.db`);
  copyFileSync(notificationsDb, scratch);
  for (const suffix of ['-wal', '-shm']) {
    if (existsSync(notificationsDb + suffix)) copyFileSync(notificationsDb + suffix, scratch + suffix);
  }
  try {
    const db = new DatabaseSync(scratch, { readOnly: true });
    try {
      return db.prepare(
        "select cast(n.Id as integer) as id, cast(n.Payload as blob) as payload, cast(h.PrimaryId as text) as handlerName "
        + 'from Notification n left join NotificationHandler h on h.RecordId = n.HandlerId '
        + 'order by cast(n.Id as integer) desc limit 200',
      ).all().map((row) => ({
        id: row.id,
        text: Buffer.from(row.payload).toString('utf8'),
        handlerName: row.handlerName ?? '',
      }));
    } finally {
      db.close();
    }
  } finally {
    for (const file of [scratch, scratch + '-wal', scratch + '-shm']) rmSync(file, { force: true });
  }
}

const toastsMatching = (marker) => readWindowsToasts().filter((toast) => toast.text.includes(marker));

const app = await launch({
  home,
  settings: { workspaces: [workspace], lastWorkspace: workspace },
  enginePath: engineWrapper,
  mainScript,
  env: { USERPROFILE: home },
});
const { run, text, close } = app;

const events = () => (existsSync(eventsFile)
  ? readFileSync(eventsFile, 'utf8').trim().split('\n').filter(Boolean).map((line) => JSON.parse(line))
  : []);
const currentState = () => {
  try { return JSON.parse(readFileSync(stateFile, 'utf8')); } catch { return { focused: false, visible: false, minimized: false, command: null }; }
};
const windowCommand = async (action, settled) => {
  writeFileSync(commandFile, action);
  return until(() => {
    const state = currentState();
    return state.command === action && settled(state) ? state : null;
  }, `the window after ${action}`, 10_000);
};
const emit = (sessionId, event) => run(`window.coreai.call(${JSON.stringify(workspace)}, 'test/emitTurn', ${JSON.stringify({ sessionId, event })}).then((envelope) => envelope.ok)`);
const openSettings = async () => {
  await run("document.querySelector('[data-nav=\"settings\"]').click()");
  await until(async () => (await text('.form-row-label')).includes('System notifications'), 'the system notifications switch');
};

try {
  await until(() => run("[...document.querySelectorAll('#nav *')].some((node) => node.textContent === " + JSON.stringify(title1) + ")"), 'the session list');
  // Start on the other session, so a click in the OS notification center would be a real switch.
  await run(`[...document.querySelectorAll('#nav *')].filter((node) => node.textContent === ${JSON.stringify(title2)}).at(-1).click()`);
  await until(async () => (await text('.chat-title'))[0] === title2, 'the other session open');
  await openSettings();

  // --- window focused: a finished turn must stay quiet
  const focused = await windowCommand('focus', (state) => state.focused);
  assert.equal(focused.focused, true, 'the window took focus');
  await emit('s1', { type: 'turn_complete', cancelled: false, turn_id: 't-focused', duration_ms: 1_200, output: `focused-quiet-${runId}` });
  await sleep(600);
  assert.equal(events().filter((entry) => entry.kind === 'show-called').length, 0, 'no notification while the window is focused');
  assert.equal(toastsMatching(`focused-quiet-${runId}`).length, 0, 'reached Windows while the window is focused');

  // --- window blur (another app in front): a finished turn must produce a real OS toast
  const blurred = await windowCommand('blur', (state) => !state.focused);
  assert.equal(blurred.focused, false, 'the window lost focus');
  await emit('s1', {
    type: 'turn_complete', cancelled: false, turn_id: 't-blur', duration_ms: 192_000,
    input_tokens: 12_000, output_tokens: 3_000, cost_usd: 0.12, output: `blurred-${runId}\nReady to review.`,
  });
  const blurToast = await until(() => toastsMatching(`blurred-${runId}`)[0], 'the toast in the Windows notification database', 15_000);
  assert.match(blurToast.text, new RegExp(`<text>Session finished — Finish build ${runId}</text>`));
  assert.match(blurToast.text, /<text>Duration: 3m 12s · completed/);
  assert.match(blurToast.text, /Cost: \$0\.12 · tokens 12K in \/ 3K out/);
  assert.match(blurToast.text, /blurred-/);
  assert.match(blurToast.handlerName.toLowerCase(), /electron|core-ai/, 'the toast belongs to the app');
  await until(() => events().some((entry) => entry.kind === 'shown'), 'Electron reporting the OS toast as shown', 10_000);

  // --- the same turn again, and a cancelled turn: neither shows a second time
  await emit('s1', { type: 'turn_complete', cancelled: false, turn_id: 't-blur', duration_ms: 192_000, output: `blurred-${runId}` });
  await emit('s1', { type: 'turn_complete', cancelled: true, turn_id: 't-cancel', output: `cancelled-${runId}` });
  await sleep(800);
  assert.equal(events().filter((entry) => entry.kind === 'show-called').length, 1, 'repeated and cancelled turns stay quiet');
  assert.equal(toastsMatching(`cancelled-${runId}`).length, 0, 'a cancelled turn reached Windows');

  // --- hidden in the tray: a failed turn must produce the failure toast
  const hidden = await windowCommand('hide', (state) => !state.visible);
  assert.deepEqual([hidden.visible, hidden.focused], [false, false]);
  await emit('s2', { type: 'error', turn_id: 'e1', message: `provider timeout ${runId}` });
  const failToast = await until(() => toastsMatching(`provider timeout ${runId}`)[0], 'the failure toast in the Windows notification database', 15_000);
  assert.match(failToast.text, new RegExp(`<text>Session failed — Refactor auth ${runId}</text>`));
  assert.match(failToast.text, /failed — provider timeout /);

  // --- the toast's click handler (the same event Windows raises when the toast is clicked) brings
  // the window back and opens the session it belongs to
  writeFileSync(commandFile, 'click');
  await until(() => {
    const state = currentState();
    return state.command === 'click' && state.visible && state.focused;
  }, 'the window back in front after the toast click', 10_000);
  await until(() => events().some((entry) => entry.kind === 'clicked'), 'the click event', 5_000);
  await until(async () => (await text('.chat-title'))[0] === title2, 'the session of the notification', 10_000);

  // --- the Settings switch turns the notifications off
  await windowCommand('show', (state) => state.visible);
  await openSettings();
  await run(`(() => {
    const row = [...document.querySelectorAll('.form-row')].find((node) => node.querySelector('.form-row-label')?.textContent === 'System notifications');
    row.querySelector('input.switch').click();
  })()`);
  await until(() => JSON.parse(readFileSync(settingsFile, 'utf8')).systemNotifications === false, 'the saved switch');
  await windowCommand('hide', (state) => !state.visible);
  await emit('s1', { type: 'turn_complete', cancelled: false, turn_id: 't-muted', duration_ms: 500, output: `muted-${runId}` });
  await sleep(800);
  assert.equal(events().filter((entry) => entry.kind === 'show-called').length, 2, 'nothing is shown once the switch is off');
  assert.equal(toastsMatching(`muted-${runId}`).length, 0, 'a muted turn reached Windows');

  console.log('system notifications smoke passed (OS toast verified in the Windows notification database)');
} finally {
  await close();
}

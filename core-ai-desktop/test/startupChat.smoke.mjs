// End-to-end smoke for a cold start: launches the built app in a throwaway home against a fake
// engine that takes seconds to initialize, and verifies the chat window is usable long before the
// engine answers, and that text typed meanwhile survives the engine becoming ready.
// Run with: npm run build && node test/startupChat.smoke.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ENGINE_DELAY_MS = 4_000;
const here = path.dirname(fileURLToPath(import.meta.url));
const electron = createRequire(import.meta.url)('electron');
const home = realpathSync(mkdtempSync(path.join(os.tmpdir(), 'coreai-startup-')));
const userData = path.join(home, 'user-data');
const workspace = path.join(home, 'project');
const engine = path.join(home, 'engine.sh');
mkdirSync(userData);
mkdirSync(workspace);
// `app-server --help` is the capability probe the app runs before the engine itself.
writeFileSync(engine, `#!/bin/sh
case "$*" in *--help*) echo "Usage: core-ai-cli app-server"; exit 0;; esac
exec "${process.execPath}" "${path.join(here, 'fixtures', 'fake-engine.mjs')}" "$@"
`);
chmodSync(engine, 0o755);
writeFileSync(path.join(userData, 'settings.json'), JSON.stringify({
  workspaces: [workspace], lastWorkspace: workspace, autoUpdate: false, computerUse: false, browserSkillEnabled: false, releaseNotesSeenVersion: '9999',
}));

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
async function until(probe, timeoutMs, what) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const value = await Promise.resolve().then(probe).catch(() => null);
    if (value) return value;
    await sleep(25);
  }
  throw new Error(`timed out waiting for ${what}`);
}

const app = spawn(electron, [path.join(here, '..'), '--remote-debugging-port=0'], {
  env: {
    ...process.env,
    HOME: home,
    CORE_AI_DESKTOP_USER_DATA: userData,
    CORE_AI_ENGINE_PATH: engine,
    FAKE_ENGINE_INIT_DELAY_MS: String(ENGINE_DELAY_MS),
  },
  stdio: 'ignore',
});

try {
  const portFile = path.join(userData, 'DevToolsActivePort');
  const port = await until(() => existsSync(portFile) && readFileSync(portFile, 'utf8').split('\n')[0], 15_000, 'the debugging port');
  const page = await until(async () => (await (await fetch(`http://127.0.0.1:${port}/json`)).json())
    .find((target) => target.type === 'page' && target.url.endsWith('/renderer/index.html')), 15_000, 'the app window');
  const socket = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
  let nextId = 0;
  const pending = new Map();
  socket.onmessage = ({ data }) => {
    const frame = JSON.parse(data);
    pending.get(frame.id)?.(frame.result?.result?.value);
    pending.delete(frame.id);
  };
  const evaluate = (expression) => new Promise((resolve) => {
    const id = ++nextId;
    pending.set(id, resolve);
    socket.send(JSON.stringify({ id, method: 'Runtime.evaluate', params: { expression, awaitPromise: true, returnByValue: true } }));
  });

  await until(() => evaluate("typeof window.coreai === 'object'"), 15_000, 'the preload bridge');
  await evaluate(`void window.coreai.engineCapabilities(${JSON.stringify(workspace)}).then(() => { window.__engineReady = true; })`);
  // Time since navigation start, so the numbers do not include Electron's own launch.
  const chatAt = await until(() => evaluate("document.querySelector('#content .chat textarea') ? performance.now() : 0"), 30_000, 'the composer');
  const engineReady = await evaluate('window.__engineReady === true');
  console.log(`chat window usable after ${Math.round(chatAt)}ms, engine ready: ${engineReady}`);
  assert.equal(engineReady, false, 'the chat window waited for the engine');
  assert.equal(await evaluate("document.querySelector('.hero-title')?.textContent"), 'What should we work on?');

  await evaluate(`(() => {
    const input = document.querySelector('#content .chat textarea');
    input.focus();
    input.value = 'typed while starting';
    input.dispatchEvent(new Event('input', { bubbles: true }));
    window.__startupComposer = input;
  })()`);
  const ready = `window.coreai.engineCapabilities(${JSON.stringify(workspace)}).then((list) => list.includes('scheduled_tasks'))`;
  assert.equal(await evaluate(ready), true, 'the engine never became ready');
  await sleep(1_500);
  assert.deepEqual(JSON.parse(await evaluate(`JSON.stringify({
    sameComposer: document.querySelector('#content .chat textarea') === window.__startupComposer,
    text: window.__startupComposer.value,
    focused: document.activeElement === window.__startupComposer,
    heroes: document.querySelectorAll('.hero-title').length,
  })`)), { sameComposer: true, text: 'typed while starting', focused: true, heroes: 1 });
  console.log('startup chat smoke passed');
} finally {
  const exited = new Promise((resolve) => { app.once('exit', resolve); });
  app.kill();
  await Promise.race([exited, sleep(10_000).then(() => app.kill('SIGKILL'))]);
  rmSync(home, { recursive: true, force: true });
}

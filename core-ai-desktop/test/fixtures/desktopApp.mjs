// Starts the built app in a throwaway home with a scripted engine, and drives it through the DevTools
// protocol: real key presses, real clicks, and the text a person would see.
import { spawn } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const electron = createRequire(import.meta.url)('electron');
const shots = process.env.SMOKE_SHOTS;
export const isMac = process.platform === 'darwin';
export const [CTRL, SHIFT, MOD] = [2, 8, isMac ? 4 : 2];
export const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

export async function until(probe, what, timeoutMs = 20_000) {
  const deadline = Date.now() + timeoutMs;
  let last = null;
  while (Date.now() < deadline) {
    const value = await Promise.resolve().then(probe).catch((error) => { last = error; return null; });
    if (value) return value;
    await sleep(40);
  }
  throw new Error(`timed out waiting for ${what}${last ? `: ${last.message}` : ''}`);
}

export function throwawayHome() {
  const home = realpathSync(mkdtempSync(path.join(os.tmpdir(), 'coreai-smoke-')));
  writeFileSync(path.join(home, '.zshrc'), "PROMPT='%% '\n");
  return home;
}

/**
 * `answers` maps an engine method to its fixed result; every other method answers with `{}`.
 * `enginePath` runs a real engine instead of the scripted one.
 * `mainScript` is a file the main process loads before the app, to stand in for a part of the system.
 */
export async function launch({ home, settings, answers = {}, env = {}, enginePath = null, mainScript = null }) {
  const userData = path.join(home, 'user-data');
  mkdirSync(userData);
  const trustState = { state: 'trusted', key: 'k', workspaceKey: 'k', fingerprint: 'f', hasExecutableInputs: false, reason: null, engineRestricted: false };
  const replies = {
    initialize: { protocolVersion: '1.0', engineVersion: 'fake', capabilities: ['transcript'], trustState },
    'session/list': { sessions: [] }, 'model/list': { models: [], connections: [] }, 'artifacts/list': { files: [] }, ...answers,
  };
  writeFileSync(path.join(home, 'engine.mjs'), `
import readline from 'node:readline';
const replies = ${JSON.stringify(replies)};
const send = (frame) => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', ...frame }) + '\\n');
readline.createInterface({ input: process.stdin }).on('line', (line) => {
  const { id, method } = JSON.parse(line);
  send({ id, result: replies[method] ?? {} });
  if (method === 'shutdown') process.exit(0);
  if (method === 'initialize') send({ method: 'engine/ready', params: {} });
});
`);
  const engineScript = path.join(home, 'engine.mjs');
  const engine = path.join(home, process.platform === 'win32' ? 'engine.cmd' : 'engine.sh');
  writeFileSync(engine, process.platform === 'win32'
    ? `@echo off\r\nif "%~2"=="--help" (echo Usage: core-ai-cli app-server & exit /b 0)\r\n"${process.execPath}" "${engineScript}" %*\r\n`
    : `#!/bin/sh
case "$*" in *--help*) echo "Usage: core-ai-cli app-server"; exit 0;; esac
exec "${process.execPath}" "${engineScript}" "$@"
`);
  if (process.platform !== 'win32') chmodSync(engine, 0o755);
  writeFileSync(path.join(userData, 'settings.json'), JSON.stringify({ autoUpdate: false, computerUse: false, browserSkillEnabled: false, releaseNotesSeenVersion: '9999', ...settings }));

  const app = spawn(electron, [...(mainScript ? ['-r', mainScript] : []), path.join(here, '..', '..'), '--remote-debugging-port=0'], {
    env: {
      ...process.env,
      HOME: home,
      ...(process.platform === 'win32' ? { USERPROFILE: home } : {}),
      ZDOTDIR: home,
      SHELL: isMac ? '/bin/zsh' : process.env.SHELL,
      CORE_AI_DESKTOP_USER_DATA: userData,
      CORE_AI_ENGINE_PATH: enginePath ?? engine,
      ...env,
    },
    stdio: 'ignore',
  });
  const close = async () => {
    const exited = new Promise((resolve) => { app.once('exit', resolve); });
    app.kill();
    await Promise.race([exited, sleep(10_000).then(() => app.kill('SIGKILL'))]);
    rmSync(home, { recursive: true, force: true });
  };
  try {
    return { ...await connect(userData), close };
  } catch (error) {
    await close();
    throw error;
  }
}

async function connect(userData) {
  const portFile = path.join(userData, 'DevToolsActivePort');
  const port = await until(() => existsSync(portFile) && readFileSync(portFile, 'utf8').split('\n')[0], 'the debugging port', 20_000);
  const page = await until(async () => (await (await fetch(`http://127.0.0.1:${port}/json`)).json())
    .find((target) => target.type === 'page' && target.url.endsWith('/renderer/index.html')), 'the app window');
  const socket = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
  let nextId = 0;
  const pending = new Map();
  const failures = [];
  socket.onmessage = ({ data }) => {
    const frame = JSON.parse(data);
    if (frame.method === 'Runtime.exceptionThrown') failures.push(frame.params.exceptionDetails.exception?.description ?? frame.params.exceptionDetails.text);
    pending.get(frame.id)?.(frame.result);
    pending.delete(frame.id);
  };
  const send = (method, params = {}) => new Promise((resolve) => {
    const id = ++nextId;
    pending.set(id, resolve);
    socket.send(JSON.stringify({ id, method, params }));
  });
  const run = async (expression) => {
    const reply = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (reply.exceptionDetails) throw new Error(reply.exceptionDetails.exception?.description ?? reply.exceptionDetails.text);
    return reply.result?.value;
  };
  const key = async (letter, modifiers) => {
    const event = { key: letter, code: `Key${letter.toUpperCase()}`, windowsVirtualKeyCode: letter.toUpperCase().charCodeAt(0), modifiers };
    await send('Input.dispatchKeyEvent', { type: 'rawKeyDown', ...event });
    await send('Input.dispatchKeyEvent', { type: 'keyUp', ...event });
  };
  const type = async (text) => {
    await send('Input.insertText', { text });
    const enter = { key: 'Enter', code: 'Enter', windowsVirtualKeyCode: 13, text: '\r' };
    await send('Input.dispatchKeyEvent', { type: 'keyDown', ...enter });
    await send('Input.dispatchKeyEvent', { type: 'keyUp', ...enter });
  };
  const shot = async (name) => {
    if (!shots) return;
    await sleep(350);
    writeFileSync(path.join(shots, `${name}.png`), Buffer.from((await send('Page.captureScreenshot', { format: 'png' })).data, 'base64'));
  };
  const text = (selector) => run(`[...document.querySelectorAll(${JSON.stringify(selector)})].filter((node) => node.checkVisibility()).map((node) => node.innerText.replace(/\\s+/g, ' ').replaceAll('/ ', '/').trim())`);
  const click = (selector, label = '') => run(`(() => {
    const node = [...document.querySelectorAll(${JSON.stringify(selector)})].find((item) => item.checkVisibility() && item.innerText.includes(${JSON.stringify(label)}));
    if (!node) throw new Error('nothing to click: ' + ${JSON.stringify(`${selector} ${label}`)});
    node.click();
  })()`);
  const tabs = () => text('.dock-tab');
  // The model picker the way a person uses it: open it, look, choose. `line` is the label of a row.
  const picker = {
    model: () => run("document.querySelector('.model-pill')?.dataset.model ?? null"),
    level: () => run("document.querySelector('.model-pill')?.dataset.level ?? null"),
    shown: () => run("document.querySelector('.model-pill')?.innerText.replace(/\\s+/g, ' ').trim() ?? null"),
    async open() {
      await until(() => run("Boolean(document.querySelector('.model-pill:not(:disabled)'))"), 'the model picker');
      if (!await run("Boolean(document.querySelector('.model-menu'))")) await run("document.querySelector('.model-pill').click()");
    },
    close: () => run("document.querySelector('.model-menu') && document.querySelector('.model-pill').click()"),
    row: (pane, line) => run(`(() => {
      const row = [...document.querySelectorAll(${JSON.stringify(pane)} + ' .model-row')].find((node) => node.querySelector('.model-row-label').textContent === ${JSON.stringify(line)});
      if (!row) throw new Error('not offered: ' + ${JSON.stringify(line)} + ' in ' + [...document.querySelectorAll(${JSON.stringify(pane)} + ' .model-row-label')].map((node) => node.textContent));
      if (row.getAttribute('aria-disabled') === 'true') throw new Error('off: ' + ${JSON.stringify(line)});
      row.click();
    })()`),
    /** The levels of the model in use, by the name they are shown under; none when it leaves no choice. */
    async levels() {
      await picker.open();
      const offered = await run("[...document.querySelectorAll('.model-menu .model-row-label')].some((node) => node.textContent === 'Thinking')");
      if (offered) await picker.row('.model-menu', 'Thinking');
      const found = offered ? await run("[...document.querySelectorAll('.model-flyout .model-row-label')].map((node) => node.textContent)") : [];
      await picker.close();
      return found;
    },
    async pick(line) {
      await picker.open();
      await picker.row('.model-menu:not(.model-flyout)', line);
    },
    async think(level) {
      await picker.open();
      await picker.row('.model-menu:not(.model-flyout)', 'Thinking');
      await picker.row('.model-flyout', level);
    },
    /** What the open page lists: headings as they are, models indented. For an account with only a few models. */
    async list() {
      if (!await run("Boolean(document.querySelector('.model-pill:not(:disabled)'))")) return [];
      await picker.open();
      const found = await run("[...document.querySelectorAll('.model-menu-body > .model-menu-heading, .model-menu-body > .model-row')].map((node) => (node.matches('.model-row') ? '  ' + node.querySelector('.model-row-label').textContent : node.textContent))");
      await picker.close();
      return found;
    },
  };
  await send('Runtime.enable');
  const resize = (width, height) => send('Emulation.setDeviceMetricsOverride', { width, height, deviceScaleFactor: 1, mobile: false });
  await resize(1440, 860);
  await until(() => run("Boolean(document.querySelector('#content .chat textarea'))"), 'the chat window');
  return { send, run, key, type, shot, text, click, tabs, picker, resize, failures };
}

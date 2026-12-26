// End-to-end smoke for approvals that come from background subagents: launches the built app in a
// throwaway home against a scripted engine, and verifies that both parallel requests can be answered
// after the main turn has ended, one at a time, each naming the subagent that asks.
// Run with: npm run build && node test/subagentApproval.smoke.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const electron = createRequire(import.meta.url)('electron');
const home = realpathSync(mkdtempSync(path.join(os.tmpdir(), 'coreai-approval-')));
const userData = path.join(home, 'user-data');
const workspace = path.join(home, 'project');
const engine = path.join(home, 'engine.sh');
const approvalLog = path.join(home, 'approvals.log');
for (const dir of [userData, workspace, path.join(home, '.core-ai')]) mkdirSync(dir);
writeFileSync(engine, `#!/bin/sh
case "$*" in *--help*) echo "Usage: core-ai-cli app-server"; exit 0;; esac
APPROVAL_LOG="${approvalLog}" exec "${process.execPath}" "${path.join(here, 'fixtures', 'approval-engine.mjs')}"
`);
chmodSync(engine, 0o755);
writeFileSync(path.join(home, '.core-ai', 'llm-providers.json'), JSON.stringify({
  version: 2, default: 'mock', serverModel: null,
  profiles: [{ id: 'mock', protocol: 'openai-compatible', label: 'Mock', baseUrl: 'http://127.0.0.1:9', apiKey: 'sk-test', models: ['mock'], defaultModel: 'mock', reasoningLevels: [], reasoningEffortMap: {}, legacyAliases: [] }],
}));
writeFileSync(path.join(userData, 'settings.json'), JSON.stringify({
  workspaces: [workspace], lastWorkspace: workspace, autoUpdate: false, computerUse: false, browserSkillEnabled: false, approvalPolicy: 'ask',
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
  env: { ...process.env, HOME: home, CORE_AI_DESKTOP_USER_DATA: userData, CORE_AI_ENGINE_PATH: engine },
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
  const titles = async () => JSON.parse(await evaluate("JSON.stringify([...document.querySelectorAll('.approval-bar .approval-title')].map((title) => title.textContent))"));
  const press = (label) => until(() => evaluate(`(() => {
    const button = [...document.querySelectorAll('.approval-bar button')].find((candidate) => candidate.textContent === '${label}');
    if (!button || button.disabled) return false;
    button.click();
    return true;
  })()`), 5_000, `the ${label} button`);

  await until(() => evaluate("Boolean(document.querySelector('#content .chat textarea'))"), 30_000, 'the composer');
  await evaluate(`window.coreai.engineCapabilities(${JSON.stringify(workspace)}).then(() => true)`);
  await sleep(500);
  await evaluate(`(() => {
    const input = document.querySelector('#content .chat textarea');
    input.value = 'start two subagents';
    input.dispatchEvent(new Event('input', { bubbles: true }));
    document.querySelector('.composer-send-btn').click();
  })()`);
  await until(async () => (await evaluate("document.querySelector('.transcript')?.innerText"))?.includes('main turn over'), 15_000, 'the main turn');
  await sleep(300);

  assert.deepEqual(await titles(), ['⚠ Subagent “job A” · run_bash_command needs approval1 of 2']);
  await press('Allow once');
  await until(async () => (await titles())[0]?.includes('job B'), 5_000, 'the second request');
  assert.deepEqual(await titles(), ['⚠ Subagent “job B” · run_bash_command needs approval']);
  await press('Deny');
  await until(async () => (await titles()).length === 0, 5_000, 'an empty queue');
  assert.equal(readFileSync(approvalLog, 'utf8'), 'call-A APPROVE\ncall-B DENY\n');
  console.log('subagent approval smoke passed');
} finally {
  const exited = new Promise((resolve) => { app.once('exit', resolve); });
  app.kill();
  await Promise.race([exited, sleep(10_000).then(() => app.kill('SIGKILL'))]);
  rmSync(home, { recursive: true, force: true });
}

import assert from 'node:assert/strict';
import { chmodSync, copyFileSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const require = createRequire(import.meta.url);
const { Antigravity, parseModels } = require('../dist/test/antigravity.js');
const { signInPage, startAgySignIn } = require('../dist/test/agySignIn.js');
const { choiceKey, modelSources } = require('../dist/test/modelMenu.js');
const { effectiveDefaultConnection, fallbackConnection, setDefaultConnection } = require('../dist/test/providerStore.js');

const windows = process.platform === 'win32';
const provider = (id, protocol = 'openai-compatible') => ({ id, protocol, label: id, baseUrl: 'https://example.com', models: ['m'], defaultModel: 'm', reasoningLevels: [], reasoningEffortMap: {}, legacyAliases: [] });

function setUp({ signedIn = true, installed = true, profiles = [], models = 'Fetching available models...\ng-1\tG One\nc-1\tC One\n' } = {}) {
  const state = { store: { version: 2, default: null, profiles }, signedIn, installed, models, commands: [], reloads: 0, pages: [], submitted: [] };
  let finish = () => undefined;
  const antigravity = new Antigravity({
    resolve: () => (state.installed ? '/bin/agy' : null),
    run: async (_file, args) => {
      state.commands.push(args.join(' '));
      if (args[0] === 'models') return { code: 0, stdout: state.models, stderr: state.models ? '' : 'Error: backend unavailable', timedOut: false };
      return state.signedIn
        ? { code: 0, stdout: 'Signed in as someone@example.com (Google OAuth).\n', stderr: '', timedOut: false }
        : { code: 1, stdout: '', stderr: "Error: not signed in; run 'agy login' to sign in\n", timedOut: false };
    },
    startSignIn: (_file, onPage) => {
      const done = new Promise((resolve) => { finish = resolve; });
      queueMicrotask(() => onPage('https://accounts.google.com/x'));
      return { done, submit: (code) => { state.submitted.push(code); state.signedIn = code === 'good'; finish(state.signedIn ? null : 'refused'); }, cancel: () => finish('Sign-in cancelled.') };
    },
    openBrowser: (url) => state.pages.push(url),
    loadStore: () => ({ store: structuredClone(state.store) }),
    saveStore: (store) => { state.store = store; },
    serverSignedIn: () => false,
    onConnectionChanged: async () => { state.reloads++; },
    onStatus: () => undefined,
  });
  return { state, antigravity };
}

const step = async (antigravity, wanted) => {
  for (let tries = 0; tries < 200 && antigravity.status().step !== wanted; tries++) await new Promise((resolve) => setImmediate(resolve));
  assert.equal(antigravity.status().step, wanted);
};

test('connecting offers the models without becoming the default', async () => {
  const { state, antigravity } = setUp({ profiles: [provider('deepseek')] });
  assert.deepEqual(await antigravity.connect(), { ok: true });
  assert.deepEqual(state.commands, ['login --status', 'models']);
  assert.equal(state.store.default, 'deepseek');
  const saved = state.store.profiles[1];
  assert.deepEqual([saved.id, saved.protocol, saved.models, saved.defaultModel], ['antigravity', 'antigravity', ['g-1', 'c-1'], 'g-1']);
  assert.equal(JSON.stringify(state.store).includes('someone@example.com'), false, 'the account is not saved');
  const status = antigravity.status();
  assert.deepEqual([status.connected, status.account, status.step, status.error], [true, 'someone@example.com', 'idle', null]);
  assert.equal(state.reloads, 1);

  await antigravity.refresh();
  assert.equal(state.reloads, 1, 'nothing changed, so no engine restarts');
  state.models = 'g-2\tG Two\n';
  await antigravity.refresh();
  assert.deepEqual(state.store.profiles[1].models, ['g-2']);
  assert.equal(state.store.profiles[1].defaultModel, 'g-2');
  assert.equal(state.reloads, 2);
});

test('signs in with the code from the browser', async () => {
  const { state, antigravity } = setUp({ signedIn: false });
  const refused = antigravity.connect();
  await step(antigravity, 'code');
  assert.deepEqual(state.pages, ['https://accounts.google.com/x']);
  antigravity.submitCode('  ');
  antigravity.submitCode('bad');
  assert.deepEqual(await refused, { ok: false, error: 'refused' });
  assert.equal(antigravity.status().connected, false);

  const accepted = antigravity.connect();
  assert.equal(antigravity.connect(), accepted, 'a second click joins the first');
  await step(antigravity, 'code');
  antigravity.submitCode('good');
  assert.deepEqual(await accepted, { ok: true });
  assert.deepEqual(state.submitted, ['bad', 'good']);

  state.signedIn = false;
  await antigravity.refresh();
  assert.deepEqual([antigravity.status().signedIn, antigravity.status().connected], [false, true], 'its chats keep their connection');
});

test('a sign-in can be cancelled', async () => {
  const { antigravity } = setUp({ signedIn: false });
  const attempt = antigravity.connect();
  await step(antigravity, 'code');
  antigravity.cancel();
  assert.deepEqual(await attempt, { ok: false, error: 'Sign-in cancelled.' });
  assert.equal(antigravity.status().step, 'idle');
});

test('says what is missing', async () => {
  const absent = setUp({ installed: false });
  assert.match((await absent.antigravity.connect()).error, /not installed/);
  assert.equal(absent.antigravity.status().installed, false);
  const failing = setUp({ models: '' });
  assert.equal((await failing.antigravity.connect()).error, 'backend unavailable');
  assert.deepEqual(failing.state.store.profiles, []);
});

test('disconnecting removes the connection and nothing else', async () => {
  const { state, antigravity } = setUp({ profiles: [provider('deepseek')] });
  await antigravity.connect();
  assert.deepEqual(await antigravity.disconnect(), { ok: true });
  assert.deepEqual(state.store.profiles.map((profile) => profile.id), ['deepseek']);
  assert.equal(state.commands.some((command) => command.includes('logout')), false);
  await antigravity.refresh();
  assert.equal(state.commands.length, 2, 'agy is left alone while it is not connected');
});

test('reads the model list and nothing around it', () => {
  assert.deepEqual(parseModels('Fetching available models...\ngemini-4-neon-high\tGemini Neon (High)\ngemini-4-neon-high\tagain\nError: x\n'), ['gemini-4-neon-high']);
});

test('only opens a sign-in page of Google', () => {
  assert.equal(signInPage('Open:\n\n  https://accounts.google.com/o?a=1\n'), 'https://accounts.google.com/o?a=1');
  assert.equal(signInPage('  https://accounts.google.com/o?a='), null, 'the line may still grow');
  assert.equal(signInPage('https://google.com.example.org/x\n'), null);
  assert.equal(signInPage('http://accounts.google.com/x\n'), null);
});

test('hands the code to agy', { skip: windows }, async () => {
  const dir = mkdtempSync(path.join(os.tmpdir(), 'fake-agy-'));
  try {
    const fake = path.join(dir, 'fakeAgy.mjs');
    copyFileSync(fileURLToPath(new URL('./fixtures/fakeAgy.mjs', import.meta.url)), fake);
    const agy = path.join(dir, 'agy');
    writeFileSync(agy, `#!/bin/sh\nexec "${process.execPath}" "${fake}" "$@"\n`);
    chmodSync(agy, 0o755);
    const signIn = async (code) => {
      const attempt = await new Promise((resolve) => {
        const started = startAgySignIn(agy, (url) => resolve({ ...started, url }));
      });
      assert.equal(attempt.url, 'https://accounts.google.com/o/oauth2/auth?state=test');
      if (code === null) attempt.cancel();
      else attempt.submit(code);
      return attempt.done;
    };
    assert.equal(await signIn('wrong'), 'the authorization code was not accepted');
    assert.equal(await signIn(null), 'Sign-in cancelled.');
    assert.equal(await signIn(' good-\ncode '), null);
    assert.ok(readFileSync(path.join(dir, 'signed-in'), 'utf8') !== null);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('a model that Antigravity offers once per thinking level is one line of the picker', () => {
  const connection = (connectionId, ...models) => ({ connectionId, kind: 'direct', label: connectionId, status: 'ready', defaultModel: models[0], models: models.map((model) => ({ model, connectionId, source: 'direct' })) });
  const connections = [connection('local', 'qwen-low', 'qwen-high'), connection('antigravity', 'g-4-high', 'g-4-xhigh', 'g-4-low', 'c-5-low', 'c-5-medium', 'c-5-high', 'solo-high', 'plain')];
  const agents = new Set(['antigravity']);
  const lines = (sources) => sources.map((source) => source.entries.map((entry) => [entry.label, entry.choice.model, entry.variants.map((variant) => variant.level).join()]));
  const [local, agy] = lines(modelSources(connections, 'antigravity', 'c-5-high', agents));
  assert.deepEqual(agy, [['g-4', 'g-4-high', 'low,high,xhigh'], ['c-5', 'c-5-high', 'low,medium,high'], ['solo-high', 'solo-high', ''], ['plain', 'plain', '']]);
  assert.deepEqual(local, [['qwen-low', 'qwen-low', ''], ['qwen-high', 'qwen-high', '']], 'only an agent sells its levels as models');
  const elsewhere = modelSources(connections, 'local', 'qwen-low', agents, [choiceKey('antigravity', 'g-4-high')])[1];
  assert.deepEqual(elsewhere.entries.slice(0, 2).map((entry) => entry.choice.model), ['g-4-high', 'c-5-medium'], 'the level used last, or the middle one');
});

test('is the default connection only when there is no model', () => {
  const store = (...profiles) => ({ version: 2, default: null, profiles });
  const agent = provider('antigravity', 'antigravity');
  assert.equal(effectiveDefaultConnection(store(agent, provider('deepseek')), true).connectionId, 'deepseek');
  assert.equal(effectiveDefaultConnection(store(agent), true).connectionId, 'server');
  assert.equal(effectiveDefaultConnection(store(agent), false).connectionId, 'antigravity');
  assert.equal(fallbackConnection(store(agent, provider('deepseek')), false), 'deepseek');
  assert.throws(() => setDefaultConnection(store(agent), 'antigravity'), /only be picked for a chat/);
});

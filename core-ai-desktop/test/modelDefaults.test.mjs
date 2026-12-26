import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import defaults from '../dist/test/modelDefaults.js';
import store from '../dist/test/providerStore.js';
import surfaces from '../dist/test/sessionSurfaces.js';
import thinking from '../dist/test/thinkingMenu.js';

const profile = (id, models, more = {}) => ({
  id, protocol: 'openai-compatible', label: id, baseUrl: 'https://example.com', models, defaultModel: models[0],
  reasoningLevels: [], reasoningEffortMap: {}, legacyAliases: [], ...more,
});
const agent = () => profile('antigravity', ['g-1', 'g-2'], { protocol: 'antigravity', label: 'Antigravity' });
const file = (...profiles) => ({ version: 2, default: null, serverModel: null, thinkingLevels: {}, profiles });

test('an agent can start new chats while everything else keeps its model', () => {
  const saved = file(agent(), profile('chatgpt', ['gpt-a', 'gpt-b']));
  store.setConnectionModel(saved, 'antigravity', 'g-2');
  const view = store.storeView(saved, 'f', undefined, { newChatAgent: 'antigravity' });
  assert.deepEqual([view.newChat.connectionId, view.newChat.defaultModel], ['antigravity', 'g-2']);
  assert.deepEqual([view.effectiveDefaultConnection.connectionId, view.effectiveDefaultConnection.defaultModel], ['chatgpt', 'gpt-a']);
});

test('new chats start with the model everything uses unless an agent was chosen that is still there', () => {
  const saved = file(profile('chatgpt', ['gpt-a']));
  for (const newChatAgent of [undefined, null, 'antigravity', 'chatgpt']) {
    assert.equal(store.storeView(saved, 'f', undefined, { newChatAgent }).newChat.connectionId, 'chatgpt', String(newChatAgent));
  }
});

test('an agent that was the only connection keeps the new chats when a model joins it', () => {
  const alone = file(agent());
  assert.equal(store.newChatAgentAfter(alone, false, undefined), 'antigravity');
  store.settleDefault(alone, false);
  assert.equal(alone.default, null, 'an agent is never the default of everything');
  const joined = file(agent(), profile('chatgpt', ['gpt-a']));
  assert.equal(store.newChatAgentAfter(joined, false, 'antigravity'), 'antigravity');
  assert.equal(store.effectiveDefaultConnection({ ...joined, default: 'antigravity' }, false).connectionId, 'chatgpt');
});

test('an agent that joins a model, or comes back, leaves new chats alone', () => {
  const joined = file(profile('chatgpt', ['gpt-a']), agent());
  assert.equal(store.newChatAgentAfter(joined, false, undefined), undefined);
  assert.equal(store.newChatAgentAfter(file(agent()), true, undefined), undefined, 'the server is a model too');
  assert.equal(store.newChatAgentAfter(file(profile('chatgpt', ['gpt-a'])), false, 'antigravity'), undefined, 'gone is forgotten');
  const settled = file(profile('chatgpt', ['gpt-a']), profile('other', ['o']));
  store.settleDefault(settled, false);
  assert.equal(settled.default, 'chatgpt');
});

test('a pick whose connection is gone is neither shown nor used', () => {
  const connections = surfaces.connectionsFromProviderStore({ profiles: [profile('chatgpt', ['gpt-a'])] });
  const input = { sessionId: null, pendingBinding: { connectionId: 'antigravity', model: 'g-1' }, currentConnectionId: null, currentModel: null, connections, defaultConnectionId: 'chatgpt', providerEffectiveDefault: { connectionId: 'chatgpt', defaultModel: 'gpt-a' } };
  assert.deepEqual(surfaces.resolveActiveBinding(input), { connectionId: 'chatgpt', model: 'gpt-a' });
  assert.deepEqual(surfaces.resolveInitialSessionBinding(input), { connectionId: 'chatgpt', model: 'gpt-a' });
});

test('a blank window follows another default model of the same connection', () => {
  const clear = (more) => surfaces.shouldClearPendingBindingOnDefaultChange({
    sessionId: null, pendingConnectionId: 'chatgpt', pendingModel: 'gpt-a', previousDefault: 'chatgpt', previousModel: 'gpt-c', nextDefault: 'chatgpt', nextModel: 'gpt-b', ...more,
  });
  assert.equal(clear({}), true);
  assert.equal(clear({ pendingModel: 'gpt-b' }), false);
  assert.equal(clear({ previousModel: 'gpt-b' }), false, 'nothing changed');
  assert.equal(clear({ sessionId: 's' }), false);
});

test('a connection starts with a model it has', () => {
  const saved = file(profile('chatgpt', ['gpt-a', 'gpt-b']));
  store.setConnectionModel(saved, 'ChatGPT', 'gpt-b');
  assert.equal(saved.profiles[0].defaultModel, 'gpt-b');
  store.setConnectionModel(saved, 'server', 'claude');
  assert.equal(saved.serverModel, 'claude');
  assert.throws(() => store.setConnectionModel(saved, 'chatgpt', 'gone'), /has no model gone/);
  assert.throws(() => store.setConnectionModel(saved, 'nobody', 'm'), /not configured/);
});

test('levels the engine saved survive an edit in the app and follow a renamed connection', () => {
  const target = path.join(mkdtempSync(path.join(os.tmpdir(), 'coreai-levels-')), 'llm-providers.json');
  writeFileSync(target, JSON.stringify({ ...file(profile('one', ['m'], { modelReasoningLevels: { m: ['low'] } })), thinkingLevels: { one: { m: 'low' }, server: { s: 'max' } } }));
  const loaded = store.loadProviderStore(target).store;
  store.upsertProfile(loaded, { originalId: 'one', id: 'one', label: 'One', baseUrl: 'https://example.com' });
  store.saveProviderStore(loaded, target);
  const again = store.loadProviderStore(target).store;
  assert.deepEqual(again.thinkingLevels, { one: { m: 'low' }, server: { s: 'max' } });
  assert.deepEqual(again.profiles[0].modelReasoningLevels, { m: ['low'] });
  store.renameProfile(again, 'one', 'two');
  assert.deepEqual(again.thinkingLevels, { two: { m: 'low' }, server: { s: 'max' } });
});

test('a new chat shows the model it will start with, also while the engine still names the old one', () => {
  const connections = surfaces.connectionsFromProviderStore({ profiles: [profile('chatgpt', ['gpt-a', 'gpt-b'], { defaultModel: 'gpt-b' })] });
  const shown = surfaces.resolveActiveBinding({
    sessionId: null, pendingBinding: null, currentConnectionId: 'chatgpt', currentModel: 'gpt-a', connections, defaultConnectionId: 'chatgpt',
  });
  const started = surfaces.resolveInitialSessionBinding({ pendingBinding: null, currentConnectionId: 'chatgpt', currentModel: 'gpt-a', connections });
  assert.deepEqual(shown, { connectionId: 'chatgpt', model: 'gpt-b' });
  assert.deepEqual(started, shown);
});

test('the server starts with the model that was just chosen, by the name it goes under there', () => {
  const engine = [{ connectionId: 'server', kind: 'server', label: 'core-ai server', status: 'ready', defaultModel: 'a', models: [{ model: 'a', connectionId: 'server' }, { model: 'b', connectionId: 'server' }] }];
  const merged = (serverModel) => surfaces.mergeConnectionsWithProviderStore(engine, surfaces.connectionsFromProviderStore({ signedIn: true, serverModel }))[0].defaultModel;
  assert.equal(merged('b'), 'b');
  assert.equal(merged('vendor/b'), 'a');
  assert.equal(merged(null), 'a');
});

test('each model brings its own levels, and no levels is not the same as unknown ones', () => {
  const [connection] = surfaces.connectionsFromProviderStore({ profiles: [profile('p', ['a', 'b'], { reasoningLevels: ['low'], modelReasoningLevels: { b: ['low', 'high'] } })] });
  assert.deepEqual(connection.models.map((entry) => entry.reasoningEfforts), [['low'], ['low', 'high']]);
  assert.equal(surfaces.connectionsFromProviderStore({ profiles: [profile('p', ['a'])] })[0].models[0].reasoningEfforts, undefined);
  assert.deepEqual(thinking.thinkingLevels(['low', 'high'], 'high'), ['low', 'high', 'off']);
  assert.deepEqual(thinking.thinkingLevels(undefined, 'off'), ['none', 'low', 'high', 'max', 'off']);
  assert.deepEqual(thinking.thinkingLevels(['low'], 'max'), ['max', 'low', 'off'], 'what is in effect is always shown');
  assert.equal(thinking.thinkingLevels([], 'off'), null);
});

test('without an engine the saved level is shown, if the model takes it', () => {
  const saved = {
    thinkingLevels: { p: { a: 'high', b: 'gone', c: 'off' } },
    profiles: [profile('p', ['a', 'b', 'c', 'd'], { reasoningLevels: ['low', 'high'], reasoningEffort: 'low' })],
  };
  const level = (connection, model) => thinking.savedThinkingLevel(saved, connection, model);
  assert.deepEqual(['a', 'b', 'c', 'd'].map((model) => level('P', model)), ['high', 'off', 'off', 'low']);
  assert.equal(level(null, null), 'off');
});

test('a server can be chosen before its models are known', () => {
  const connections = surfaces.connectionsFromProviderStore({ profiles: [profile('p', ['a'])], signedIn: true });
  const groups = defaults.defaultGroups(connections, { connectionId: 'p', label: 'p', defaultModel: 'a' });
  assert.deepEqual(groups.map((group) => group.choices.map((choice) => [choice.connectionId, choice.model])), [[['p', 'a']], [['server', '']]]);
});

import { test } from 'node:test';
import assert from 'node:assert/strict';
import sessionSurfaces from '../dist/test/sessionSurfaces.js';

const {
  connectionsFromProviderStore,
  createSurface,
  dockEntryId,
  ensureDockTab,
  mergeConnectionsWithProviderStore,
  removeDockTab,
  SessionSurfaces,
  legacyProviderForConnection,
  normalizeConnectionId,
  normalizeConnectionsFromModelList,
  pickModelForConnectionSwitch,
  resolveActiveBinding,
  resolveInitialSessionBinding,
  scopedModelsForConnection,
  shouldClearPendingBindingOnDefaultChange,
  terminalIdOf,
  terminalIds,
} = sessionSurfaces;

test('a surface starts blank, empty-docked and unflagged', () => {
  assert.deepEqual(createSurface(), {
    draft: '',
    tab: 'chat',
    dock: 'none',
    lastDock: null,
    openDockTabs: [],
    dockFullscreen: false,
    artifactScope: 'session',
    activeArtifactPath: null,
    artifactSource: false,
    artifactUnread: false,
    artifactDismissedForTurn: false,
    browserDismissedForTurn: false,
  });
});

test('ensureDockTab deduplicates and removeDockTab tracks removed index', () => {
  let tabs = [];
  tabs = ensureDockTab(tabs, { kind: 'artifact', path: 'a.md' });
  tabs = ensureDockTab(tabs, { kind: 'browser' });
  tabs = ensureDockTab(tabs, { kind: 'artifact', path: 'a.md' });
  assert.deepEqual(tabs, [{ kind: 'artifact', path: 'a.md' }, { kind: 'browser' }]);

  const removed = removeDockTab(tabs, { kind: 'artifact', path: 'a.md' });
  assert.equal(removed.removedIndex, 0);
  assert.deepEqual(removed.tabs, [{ kind: 'browser' }]);
});

test('a session keeps one surface across lookups; peek does not create one', () => {
  const surfaces = new SessionSurfaces();

  assert.equal(surfaces.peek('a'), undefined);
  const first = surfaces.get('a');
  first.draft = 'half-written';
  first.dock = 'artifacts';

  assert.equal(surfaces.get('a'), first);
  assert.equal(surfaces.peek('a')?.draft, 'half-written');
  assert.notEqual(surfaces.get('b'), first);
});

test('the +New window has its own surface, and adopt moves it onto the created session', () => {
  const surfaces = new SessionSurfaces();
  const real = surfaces.get('a');
  real.draft = 'from a';

  const draft = surfaces.get(null);
  draft.draft = 'first message';
  draft.dock = 'browser';

  const adopted = surfaces.adopt('new-session');
  assert.equal(adopted, draft);
  assert.equal(surfaces.get('new-session'), draft);
  assert.equal(surfaces.get('new-session')?.dock, 'browser');
  assert.equal(surfaces.get('a')?.draft, 'from a');

  const nextDraft = surfaces.get(null);
  assert.notEqual(nextDraft, draft);
  assert.equal(nextDraft.draft, '');
  assert.equal(nextDraft.dock, 'none');
});

test('resetDraft discards the blank window without touching real sessions', () => {
  const surfaces = new SessionSurfaces();
  const real = surfaces.get('a');
  real.draft = 'kept';
  const draft = surfaces.get(null);
  draft.draft = 'abandoned';

  const fresh = surfaces.resetDraft();
  assert.notEqual(fresh, draft);
  assert.equal(fresh.draft, '');
  assert.equal(surfaces.get(null), fresh);
  assert.equal(surfaces.get('a')?.draft, 'kept');
});

test('delete drops only that session', () => {
  const surfaces = new SessionSurfaces();
  surfaces.get('a').draft = 'a';
  surfaces.get('b').draft = 'b';

  surfaces.delete('a');

  assert.equal(surfaces.peek('a'), undefined);
  assert.equal(surfaces.get('b').draft, 'b');
  assert.equal(surfaces.get('a').draft, '');
});

test('normalizeConnectionsFromModelList orders v2 default connection first and falls back to flat models on legacy engine', () => {
  const v2 = normalizeConnectionsFromModelList({
    source: 'mixed',
    defaultConnectionId: 'minimax',
    connections: [
      {
        connectionId: 'server',
        kind: 'server',
        label: 'core-ai server',
        endpointHost: 'uat.example.com',
        status: 'ready',
        defaultModel: 'claude-sonnet-4',
        models: [{ model: 'claude-sonnet-4', upstreamProvider: 'Anthropic', connectionId: 'server', source: 'server' }],
      },
      {
        connectionId: 'minimax',
        kind: 'direct',
        label: 'MiniMax',
        endpointHost: 'api.minimax.cn',
        status: 'ready',
        defaultModel: 'MiniMax-M4',
        models: [
          { model: 'MiniMax-M4', connectionId: 'minimax', source: 'direct' },
          { model: 'MiniMax-M3', connectionId: 'minimax', source: 'direct' },
        ],
      },
    ],
  });
  assert.equal(v2.length, 2);
  assert.equal(v2[0].connectionId, 'minimax');
  assert.equal(v2[1].connectionId, 'server');

  // Legacy engine (no connections[]) groups flat models by source / providerType without throwing.
  const legacy = normalizeConnectionsFromModelList({
    source: 'mixed',
    models: [
      { model: 'claude-sonnet-4', providerType: 'litellm', provider: 'Anthropic', source: 'server' },
      { model: 'deepseek-chat', providerType: 'litellm', provider: 'DeepSeek', source: 'server' },
      { model: 'MiniMax-M4', providerType: 'deepseek', provider: 'Minimax', source: 'direct' },
    ],
  }, 'uat.example.com');
  assert.equal(legacy.length, 2);
  assert.equal(legacy[0].connectionId, 'server');
  assert.equal(legacy[0].endpointHost, 'uat.example.com');
  assert.equal(legacy[0].models.length, 2);
  assert.equal(legacy[1].connectionId, 'deepseek');
  assert.equal(legacy[1].label, 'Minimax');
  assert.deepEqual(legacy[1].models.map((m) => m.model), ['MiniMax-M4']);
});

test('scopedModelsForConnection strictly filters to the active connection and marks unlisted models', () => {
  const connections = normalizeConnectionsFromModelList({
    defaultConnectionId: 'minimax',
    connections: [
      {
        connectionId: 'minimax',
        kind: 'direct',
        label: 'MiniMax',
        status: 'ready',
        defaultModel: 'MiniMax-M4',
        models: [
          { model: 'MiniMax-M4', connectionId: 'minimax', source: 'direct' },
          { model: 'MiniMax-M3', connectionId: 'minimax', source: 'direct' },
        ],
      },
      {
        connectionId: 'server',
        kind: 'server',
        label: 'core-ai server',
        status: 'ready',
        defaultModel: 'claude-sonnet-4',
        models: [
          { model: 'claude-sonnet-4', connectionId: 'server', source: 'server' },
        ],
      },
    ],
  });

  const direct = scopedModelsForConnection(connections, 'minimax', 'MiniMax-M4');
  assert.equal(direct.unlisted, false);
  assert.deepEqual(direct.models.map((m) => m.model), ['MiniMax-M4', 'MiniMax-M3']);

  const unlisted = scopedModelsForConnection(connections, 'minimax', 'MiniMax-Custom-99');
  assert.equal(unlisted.unlisted, true);
  assert.equal(unlisted.models[0].model, 'MiniMax-Custom-99');
  assert.equal(unlisted.models[0].displayName, 'MiniMax-Custom-99 (unlisted)');
  assert.equal(unlisted.models.length, 3);

  assert.equal(pickModelForConnectionSwitch(connections[0]), 'MiniMax-M4');
  assert.equal(normalizeConnectionId('litellm'), 'server');
  assert.equal(legacyProviderForConnection('server'), 'litellm');
  assert.equal(legacyProviderForConnection('minimax'), 'minimax');
});

test('pendingBinding and resolveInitialSessionBinding enforce blank-window and first-message pinning semantics (R2)', () => {
  const connections = normalizeConnectionsFromModelList({
    defaultConnectionId: 'minimax',
    connections: [
      {
        connectionId: 'minimax',
        kind: 'direct',
        label: 'MiniMax',
        status: 'ready',
        defaultModel: 'MiniMax-M4',
        models: [{ model: 'MiniMax-M4', connectionId: 'minimax', source: 'direct' }],
      },
      {
        connectionId: 'server',
        kind: 'server',
        label: 'core-ai server',
        status: 'ready',
        defaultModel: 'claude-sonnet-4',
        models: [{ model: 'claude-sonnet-4', connectionId: 'server', source: 'server' }],
      },
    ],
  });
  const effectiveDefault = {
    connectionId: 'minimax',
    kind: 'direct',
    label: 'MiniMax',
    endpointHost: 'api.minimax.cn',
    defaultModel: 'MiniMax-M4',
  };

  // Blank window without manual pick follows global default.
  const blankDefault = resolveActiveBinding({
    sessionId: null,
    pendingBinding: null,
    currentConnectionId: null,
    currentModel: null,
    connections,
    defaultConnectionId: 'minimax',
    providerEffectiveDefault: effectiveDefault,
  });
  assert.deepEqual(blankDefault, { connectionId: 'minimax', model: 'MiniMax-M4' });

  // Blank window with pendingBinding preserves user pick even if defaultConnectionId changes.
  const blankPinned = resolveActiveBinding({
    sessionId: null,
    pendingBinding: { connectionId: 'server', model: 'claude-sonnet-4' },
    currentConnectionId: 'minimax',
    currentModel: 'MiniMax-M4',
    connections,
    defaultConnectionId: 'minimax',
    providerEffectiveDefault: effectiveDefault,
  });
  assert.deepEqual(blankPinned, { connectionId: 'server', model: 'claude-sonnet-4' });

  // R2: First message in untouched blank window still resolves explicit (connectionId, model) to pin in sidecar.
  const initialDefault = resolveInitialSessionBinding({
    pendingBinding: null,
    currentConnectionId: null,
    currentModel: null,
    connections,
    providerEffectiveDefault: effectiveDefault,
  });
  assert.deepEqual(initialDefault, { connectionId: 'minimax', model: 'MiniMax-M4' });

  // R2: First message with pendingBinding pins the pendingBinding.
  const initialPending = resolveInitialSessionBinding({
    pendingBinding: { connectionId: 'server', model: 'claude-sonnet-4' },
    currentConnectionId: 'minimax',
    currentModel: 'MiniMax-M4',
    connections,
    providerEffectiveDefault: effectiveDefault,
  });
  assert.deepEqual(initialPending, { connectionId: 'server', model: 'claude-sonnet-4' });
});

const MINIMAX_MODELS = [
  'MiniMax-M4',
  'MiniMax-M3.1-Flash',
  'MiniMax-M3',
  'MiniMax-M2.7',
  'MiniMax-M2.7-highspeed',
  'MiniMax-M2.5',
  'MiniMax-M2.5-highspeed',
  'MiniMax-M2.1',
  'MiniMax-M2.1-highspeed',
  'MiniMax-M2',
];

test('a default change overrides stale engine connections with the provider store (part 1 regression)', () => {
  // The engine answered before the reload: it still reports the server default and an outdated
  // MiniMax model row. The provider store is the new truth after the user picked MiniMax.
  const stale = normalizeConnectionsFromModelList({
    source: 'mixed',
    defaultConnectionId: 'server',
    connections: [
      {
        connectionId: 'server',
        kind: 'server',
        label: 'core-ai server',
        status: 'ready',
        defaultModel: 'claude-sonnet-4',
        models: [{ model: 'claude-sonnet-4', connectionId: 'server', source: 'server' }],
      },
      {
        connectionId: 'deepseek',
        kind: 'direct',
        label: 'Minimax',
        status: 'ready',
        defaultModel: 'MiniMax-Old',
        models: [{ model: 'MiniMax-Old', connectionId: 'deepseek', source: 'direct' }],
      },
    ],
  });
  const store = connectionsFromProviderStore({
    profiles: [{
      id: 'deepseek',
      label: 'Minimax',
      endpointHost: 'api.minimax.cn',
      models: MINIMAX_MODELS,
      defaultModel: 'MiniMax-M4',
      reasoningLevels: ['low', 'high', 'max'],
    }],
    signedIn: true,
    serverHost: 'uat.example.com',
    serverModel: 'claude-sonnet-4',
  });

  const merged = mergeConnectionsWithProviderStore(stale, store, 'deepseek');
  assert.equal(merged[0].connectionId, 'deepseek');
  const scoped = scopedModelsForConnection(merged, 'deepseek', 'MiniMax-M4');
  assert.deepEqual(scoped.models.map((entry) => entry.model), MINIMAX_MODELS);
  assert.ok(scoped.models.every((entry) => entry.connectionId === 'deepseek'));

  // A blank window follows the new default instead of the engine's stale server binding.
  const binding = resolveActiveBinding({
    sessionId: null,
    pendingBinding: null,
    currentConnectionId: 'server',
    currentModel: 'claude-sonnet-4',
    connections: merged,
    defaultConnectionId: 'deepseek',
    providerEffectiveDefault: {
      connectionId: 'deepseek',
      kind: 'direct',
      label: 'Minimax',
      endpointHost: 'api.minimax.cn',
      defaultModel: 'MiniMax-M4',
    },
  });
  assert.deepEqual(binding, { connectionId: 'deepseek', model: 'MiniMax-M4' });
});

test('without an engine the composer falls back to the provider store profiles', () => {
  const store = connectionsFromProviderStore({
    profiles: [{
      id: 'deepseek',
      label: 'Minimax',
      endpointHost: 'api.minimax.cn',
      models: ['MiniMax-M4', 'MiniMax-M3'],
      defaultModel: 'MiniMax-M3',
    }],
    signedIn: false,
  });
  const merged = mergeConnectionsWithProviderStore([], store, 'deepseek');
  assert.equal(merged.length, 1);
  assert.equal(merged[0].connectionId, 'deepseek');
  assert.equal(merged[0].label, 'Minimax');
  assert.equal(merged[0].endpointHost, 'api.minimax.cn');
  assert.equal(merged[0].defaultModel, 'MiniMax-M3');
  assert.deepEqual(merged[0].models.map((entry) => entry.model), ['MiniMax-M4', 'MiniMax-M3']);
});

test('a blank window follows a default change while a conversation keeps its pinned binding', () => {
  assert.equal(shouldClearPendingBindingOnDefaultChange({
    sessionId: null,
    pendingConnectionId: 'server',
    previousDefault: 'server',
    nextDefault: 'deepseek',
  }), true);
  // A model picked on the new default already is not stale.
  assert.equal(shouldClearPendingBindingOnDefaultChange({
    sessionId: null,
    pendingConnectionId: 'deepseek',
    previousDefault: 'server',
    nextDefault: 'deepseek',
  }), false);
  // Nothing pending, nothing to clear.
  assert.equal(shouldClearPendingBindingOnDefaultChange({
    sessionId: null,
    pendingConnectionId: null,
    previousDefault: 'server',
    nextDefault: 'deepseek',
  }), false);
  // An existing conversation keeps its own sidecar binding whatever the global default does.
  assert.equal(shouldClearPendingBindingOnDefaultChange({
    sessionId: 'session-1',
    pendingConnectionId: 'server',
    previousDefault: 'server',
    nextDefault: 'deepseek',
  }), false);
  // The same default reported twice is not a change.
  assert.equal(shouldClearPendingBindingOnDefaultChange({
    sessionId: null,
    pendingConnectionId: 'server',
    previousDefault: 'deepseek',
    nextDefault: 'deepseek',
  }), false);
});

test('terminal tabs are told apart by id and released with the surface that held them', () => {
  const dropped = [];
  const store = new SessionSurfaces((surface) => dropped.push(...terminalIds(surface)));
  const tab = (id) => ({ kind: 'terminal', id });
  let tabs = ensureDockTab(ensureDockTab(ensureDockTab([], tab('a')), tab('b')), tab('a'));
  assert.deepEqual(tabs.map(dockEntryId), ['terminal:a', 'terminal:b']);
  assert.deepEqual([terminalIdOf('terminal:a'), terminalIdOf('files')], ['a', null]);

  store.get(null).openDockTabs = [{ kind: 'files' }, ...tabs];
  assert.deepEqual(store.renewDraft().openDockTabs, tabs, '+New keeps running terminals and nothing else');
  assert.deepEqual(dropped, []);
  store.adopt('s1');
  store.resetDraft();
  assert.deepEqual(dropped, [], 'they moved onto the session');
  store.delete('s1');
  assert.deepEqual(dropped, ['a', 'b']);
});

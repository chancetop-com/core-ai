import { test } from 'node:test';
import assert from 'node:assert/strict';
import sessionSurfaces from '../dist/test/sessionSurfaces.js';

const {
  createSurface,
  SessionSurfaces,
  legacyProviderForConnection,
  normalizeConnectionId,
  normalizeConnectionsFromModelList,
  pickModelForConnectionSwitch,
  resolveActiveBinding,
  resolveInitialSessionBinding,
  scopedModelsForConnection,
} = sessionSurfaces;

test('a surface starts blank, empty-docked and unflagged', () => {
  assert.deepEqual(createSurface(), {
    draft: '',
    dock: 'none',
    dockFullscreen: false,
    artifactScope: 'session',
    activeArtifactPath: null,
    artifactSource: false,
    artifactUnread: false,
    artifactDismissedForTurn: false,
  });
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

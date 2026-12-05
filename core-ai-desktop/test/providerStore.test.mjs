import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import * as storeModule from '../dist/test/providerStore.js';

const {
  PRESET_KEYS,
  STORE_VERSION,
  V1_BACKUP_NAME,
  blankStore,
  deleteProfile,
  effectiveDefaultConnection,
  fallbackConnection,
  isReservedId,
  isValidSlug,
  loadProviderStore,
  maskKey,
  preset,
  presetMismatch,
  presets,
  renameProfile,
  resolveProfile,
  saveProviderStore,
  setDefaultConnection,
  slugifyLabel,
  storeView,
  toProfileView,
  upsertProfile,
} = storeModule;

function tempFile() {
  return path.join(mkdtempSync(path.join(os.tmpdir(), 'coreai-providers-')), 'llm-providers.json');
}

test('a missing store loads empty', () => {
  const loaded = loadProviderStore(tempFile());
  assert.equal(loaded.error, undefined);
  assert.deepEqual(loaded.store, blankStore());
});

test('save/load roundtrip keeps profiles, default and server model', () => {
  const file = tempFile();
  const store = blankStore();
  upsertProfile(store, { type: 'deepseek', baseUrl: 'https://api.deepseek.com/v1' }, 'sk-123456789');
  store.default = 'deepseek';
  store.serverModel = 'deepseek-v4-flash';
  saveProviderStore(store, file);

  const loaded = loadProviderStore(file);
  assert.equal(loaded.error, undefined);
  assert.equal(loaded.store.default, 'deepseek');
  assert.equal(loaded.store.serverModel, 'deepseek-v4-flash');
  assert.equal(loaded.store.profiles.length, 1);
  assert.equal(loaded.store.profiles[0].apiKey, 'sk-123456789');
  assert.equal(loaded.store.profiles[0].defaultModel, 'deepseek-chat');
  assert.equal(loaded.store.profiles[0].reasoningEffortMap.max, 'xhigh');
});

test('the serialized file never exposes the key through the profile view', () => {
  const profile = preset('deepseek');
  profile.apiKey = 'sk-abcdef123456';
  const view = toProfileView(profile);
  assert.equal(view.hasApiKey, true);
  assert.equal(view.apiKeyHint, '••••3456');
  assert.equal('apiKey' in view, false);
  assert.equal(maskKey('short'), '••••');
  assert.equal(maskKey(null), null);
});

test('upsert keeps the saved key when the caller leaves apiKey empty, and clearApiKey removes it', () => {
  const store = blankStore();
  upsertProfile(store, { type: 'deepseek', baseUrl: 'https://api.deepseek.com/v1' }, 'sk-first');
  const kept = upsertProfile(store, { type: 'deepseek', baseUrl: 'https://proxy.example/v1' });
  assert.equal(kept.apiKey, 'sk-first');
  assert.equal(kept.baseUrl, 'https://proxy.example/v1');
  const cleared = upsertProfile(store, { type: 'deepseek', baseUrl: 'https://proxy.example/v1' }, null, true);
  assert.equal(cleared.apiKey, undefined);
});

test('upsert validates type and base URL', () => {
  const store = blankStore();
  assert.throws(() => upsertProfile(store, { type: 'azure', baseUrl: 'https://x/v1' }), /unsupported provider type/);
  assert.throws(() => upsertProfile(store, { type: 'openai', baseUrl: 'ftp://x' }), /http/);
  assert.throws(() => upsertProfile(store, { type: 'openai', baseUrl: 'https://x/v1/chat/completions' }), /API root/);
});

test('delete clears a dangling default and fallback prefers a profile', () => {
  const store = blankStore();
  upsertProfile(store, { type: 'deepseek', baseUrl: 'https://api.deepseek.com/v1' }, 'k');
  store.default = 'deepseek';
  assert.equal(deleteProfile(store, 'deepseek'), true);
  assert.equal(store.default, null);
  assert.equal(fallbackConnection(store, false), null);
  upsertProfile(store, { type: 'openai', baseUrl: 'https://api.openai.com/v1' }, 'k');
  assert.equal(fallbackConnection(store, true), 'openai');
  assert.throws(() => setDefaultConnection(store, 'deepseek'), /not configured/);
});

test('a corrupt file reports an error and loads empty', () => {
  const file = tempFile();
  writeFileSync(file, '{not-json');
  const loaded = loadProviderStore(file);
  assert.ok(loaded.error);
  assert.equal(loaded.store.profiles.length, 0);
  assert.ok(readFileSync(file, 'utf8').includes('not-json'));
});

test('storeView carries profiles and v2 metadata but never the raw key', () => {
  const store = blankStore();
  upsertProfile(store, { type: 'deepseek', baseUrl: 'https://api.deepseek.com/v1' }, 'sk-secret-value');
  const view = storeView(store, '/tmp/llm-providers.json', undefined, {
    signedIn: true,
    activeServerHost: 'uat.example.com',
    pendingReloadWorkspaces: ['/ws/a'],
  });
  assert.equal(view.profiles[0].hasApiKey, true);
  assert.equal(view.profiles[0].apiKey, undefined);
  assert.equal(view.profiles[0].endpointHost, 'api.deepseek.com');
  assert.equal(view.profiles[0].presetMismatch, false);
  assert.equal(view.effectiveDefaultConnection.connectionId, 'deepseek');
  assert.equal(view.defaultReason, 'first_direct');
  assert.equal(view.activeServerHost, 'uat.example.com');
  assert.deepEqual(view.pendingReloadWorkspaces, ['/ws/a']);
  assert.equal(JSON.stringify(view).includes('sk-secret-value'), false);
});

test('reads v1 disguised MiniMax without writing and backs up llm-providers.v1.bak before first v2 write', () => {
  const file = tempFile();
  const backup = path.join(path.dirname(file), V1_BACKUP_NAME);
  const v1Json = JSON.stringify({
    version: 1,
    default: 'deepseek',
    profiles: [
      {
        id: 'deepseek',
        type: 'deepseek',
        label: 'Minimax',
        baseUrl: 'https://api.minimax.cn/v1',
        apiKey: 'sk-fake-minimax',
        models: ['MiniMax-M4', 'MiniMax-M3'],
        defaultModel: 'MiniMax-M4',
        reasoningLevels: ['low', 'high', 'max'],
        reasoningEffortMap: { low: 'low', high: 'high', max: 'xhigh' },
      },
    ],
  }, null, 2);
  writeFileSync(file, v1Json);

  const loaded = loadProviderStore(file);
  assert.equal(loaded.error, undefined);
  assert.equal(loaded.store.version, 1);
  assert.equal(readFileSync(file, 'utf8'), v1Json);
  assert.equal(loaded.store.profiles.length, 1);
  const profile = loaded.store.profiles[0];
  assert.equal(profile.id, 'deepseek');
  assert.equal(profile.protocol, 'openai-compatible');
  assert.equal(profile.preset, null);
  assert.equal(presetMismatch(profile), true);

  saveProviderStore(loaded.store, file);
  assert.equal(readFileSync(backup, 'utf8'), v1Json);
  const v2 = loadProviderStore(file);
  assert.equal(v2.store.version, STORE_VERSION);

  // Subsequent v2 writes must preserve the original v1 backup verbatim.
  v2.store.serverModel = 'claude-sonnet-4';
  saveProviderStore(v2.store, file);
  assert.equal(readFileSync(backup, 'utf8'), v1Json);
});

test('v1 migration carries the legacy agent.properties reasoning effort into the saved v2 profile', () => {
  const file = tempFile();
  writeFileSync(file, JSON.stringify({
    version: 1,
    default: 'deepseek',
    profiles: [
      {
        id: 'deepseek',
        type: 'deepseek',
        label: 'DeepSeek',
        baseUrl: 'https://api.deepseek.com/v1',
        models: ['deepseek-chat', 'deepseek-reasoner'],
        defaultModel: 'deepseek-chat',
        reasoningLevels: ['low', 'high', 'max'],
        reasoningEffortMap: { low: 'low', high: 'high', max: 'xhigh' },
      },
      {
        id: 'openai',
        type: 'openai',
        label: 'OpenAI-compatible',
        baseUrl: 'https://api.openai.com/v1',
        reasoningEffort: 'low',
      },
    ],
  }, null, 2));
  writeFileSync(
    path.join(path.dirname(file), 'agent.properties'),
    'deepseek.request.extra_body={"reasoning_effort":"xhigh"}\n',
  );

  const loaded = loadProviderStore(file);
  assert.equal(loaded.error, undefined);
  assert.equal(loaded.store.version, 1);
  assert.equal(loaded.store.profiles.find((profile) => profile.id === 'deepseek')?.reasoningEffort, 'max');
  // The profile's own field wins over the legacy file.
  assert.equal(loaded.store.profiles.find((profile) => profile.id === 'openai')?.reasoningEffort, 'low');

  // This is the desktop path that used to lose the level: load -> change default -> save.
  setDefaultConnection(loaded.store, 'deepseek');
  saveProviderStore(loaded.store, file);

  const saved = JSON.parse(readFileSync(file, 'utf8'));
  assert.equal(saved.version, STORE_VERSION);
  assert.equal(saved.profiles.find((profile) => profile.id === 'deepseek').reasoningEffort, 'max');
  assert.equal(saved.profiles.find((profile) => profile.id === 'openai').reasoningEffort, 'low');
});

test('v1 migration falls back to the gateway-wide llm.request.extra_body like the CLI', () => {
  const file = tempFile();
  writeFileSync(file, JSON.stringify({
    profiles: [{
      id: 'deepseek',
      type: 'deepseek',
      baseUrl: 'https://api.deepseek.com/v1',
      reasoningLevels: ['low', 'high', 'max'],
      reasoningEffortMap: { low: 'low', high: 'high', max: 'xhigh' },
    }],
  }, null, 2));
  // The escaped colon is how a Java properties writer stores JSON.
  writeFileSync(
    path.join(path.dirname(file), 'agent.properties'),
    'llm.request.extra_body={"reasoning_effort"\\:"max"}\n',
  );

  const loaded = loadProviderStore(file);
  assert.equal(loaded.error, undefined);
  assert.equal(loaded.store.profiles[0].reasoningEffort, 'max');
});

test('v1 migration leaves reasoningEffort absent when no legacy entry exists', () => {
  const file = tempFile();
  writeFileSync(file, JSON.stringify({
    version: 1,
    profiles: [{
      id: 'deepseek',
      type: 'deepseek',
      baseUrl: 'https://api.deepseek.com/v1',
      reasoningLevels: ['low', 'high', 'max'],
      reasoningEffortMap: { low: 'low', high: 'high', max: 'xhigh' },
    }],
  }, null, 2));
  writeFileSync(path.join(path.dirname(file), 'agent.properties'), 'deepseek.request.extra_body={}\n');

  const loaded = loadProviderStore(file);
  assert.equal(loaded.error, undefined);
  assert.equal(loaded.store.profiles[0].reasoningEffort, null);
});

test('an existing v2 profile keeps its own reasoningEffort and never re-reads agent.properties', () => {
  const file = tempFile();
  writeFileSync(file, JSON.stringify({
    version: 2,
    profiles: [{
      id: 'deepseek',
      type: 'deepseek',
      baseUrl: 'https://api.deepseek.com/v1',
      reasoningLevels: ['low', 'high', 'max'],
      reasoningEffortMap: { low: 'low', high: 'high', max: 'xhigh' },
      reasoningEffort: 'low',
    }],
  }, null, 2));
  writeFileSync(
    path.join(path.dirname(file), 'agent.properties'),
    'deepseek.request.extra_body={"reasoning_effort":"xhigh"}\n',
  );

  assert.equal(loadProviderStore(file).store.profiles[0].reasoningEffort, 'low');

  // A v2 profile without an effort means "off"; a stale legacy entry must not resurrect it.
  const unset = JSON.parse(readFileSync(file, 'utf8'));
  delete unset.profiles[0].reasoningEffort;
  writeFileSync(file, JSON.stringify(unset, null, 2));

  assert.equal(loadProviderStore(file).store.profiles[0].reasoningEffort, null);
});

test('five D5-A preset templates keep max->xhigh exclusively on deepseek', () => {
  assert.deepEqual([...PRESET_KEYS], ['deepseek', 'minimax', 'openrouter', 'openai', 'custom']);
  const all = presets();
  assert.deepEqual(all.deepseek.reasoningEffortMap, { low: 'low', high: 'high', max: 'xhigh' });
  assert.deepEqual(all.deepseek.reasoningLevels, ['low', 'high', 'max']);
  assert.equal(all.deepseek.reasoningEffort, null);

  assert.equal(all.minimax.baseUrl, 'https://api.minimax.cn/v1');
  assert.deepEqual(all.minimax.models, []);
  assert.equal(all.minimax.defaultModel, null);
  assert.deepEqual(all.minimax.reasoningEffortMap, {});
  assert.equal(all.minimax.reasoningEffort, null);

  assert.equal(all.custom.baseUrl, '');
  assert.equal(all.custom.label, 'Custom OpenAI-compatible');
  assert.deepEqual(all.custom.models, []);
  assert.equal(all.custom.defaultModel, null);
  assert.deepEqual(all.custom.reasoningEffortMap, {});
  assert.equal(all.custom.reasoningEffort, null);

  for (const key of ['minimax', 'openrouter', 'openai', 'custom']) {
    assert.deepEqual(all[key].reasoningEffortMap, {}, `${key} must not inherit max->xhigh`);
    assert.equal(all[key].reasoningEffort, null, `${key} reasoningEffort must start null`);
  }
});

test('validates slugs, reserved IDs, protocol, reasoningEffort and legacyAlias conflicts matching Java LlmProviderValidator', () => {
  const store = blankStore();

  for (const reserved of ['server', 'litellm', 'llm', 'llmProvider', 'core-ai']) {
    assert.equal(isReservedId(reserved), true);
    assert.throws(() => upsertProfile(store, { id: reserved, baseUrl: 'https://api.minimax.cn/v1' }), /reserved/i);
  }

  for (const badSlug of ['-bad', 'HasUpper', 'has space', 'a'.repeat(65)]) {
    assert.equal(isValidSlug(badSlug), false);
    assert.throws(() => upsertProfile(store, { id: badSlug, baseUrl: 'https://api.minimax.cn/v1' }), /slug/i);
  }

  // Underscore is permitted in v2 slugs (R9).
  assert.equal(isValidSlug('my_gateway'), true);
  const gw = upsertProfile(store, { id: 'my_gateway', label: 'My Gateway', baseUrl: 'https://gw.example.com/v1/' });
  assert.equal(gw.id, 'my_gateway');
  assert.equal(gw.baseUrl, 'https://gw.example.com/v1');

  assert.throws(
    () => upsertProfile(store, { id: 'bad-proto', protocol: 'anthropic', baseUrl: 'https://api.example.com/v1' }),
    /unsupported protocol/,
  );

  // reasoningEffort validated against reasoningLevels when present, else ReasoningEffort enum.
  assert.throws(
    () => upsertProfile(store, {
      id: 'ds-check',
      preset: 'deepseek',
      baseUrl: 'https://api.deepseek.com/v1',
      reasoningLevels: ['low', 'high', 'max'],
      reasoningEffort: 'none',
    }),
    /not in reasoningLevels/,
  );
  const validEmptyLevels = upsertProfile(store, {
    id: 'mm-effort',
    preset: 'minimax',
    baseUrl: 'https://api.minimax.cn/v1',
    reasoningLevels: [],
    reasoningEffort: 'balanced',
  });
  assert.equal(validEmptyLevels.reasoningEffort, 'high');
  assert.throws(
    () => upsertProfile(store, {
      id: 'mm-bad-effort',
      preset: 'minimax',
      baseUrl: 'https://api.minimax.cn/v1',
      reasoningLevels: [],
      reasoningEffort: 'turbo-invalid',
    }),
    /invalid reasoningEffort/,
  );

  // legacyAliases cannot collide with existing profile id or reserved words.
  upsertProfile(store, { id: 'deepseek', preset: 'deepseek', baseUrl: 'https://api.deepseek.com/v1' });
  assert.throws(
    () => upsertProfile(store, {
      id: 'minimax',
      preset: 'minimax',
      baseUrl: 'https://api.minimax.cn/v1',
      legacyAliases: ['deepseek'],
    }),
    /conflicts with existing profile id/,
  );
  assert.throws(
    () => upsertProfile(store, {
      id: 'minimax',
      preset: 'minimax',
      baseUrl: 'https://api.minimax.cn/v1',
      legacyAliases: ['server'],
    }),
    /reserved/,
  );
});

test('effectiveDefaultConnection 8-scenario matrix matches Java ProviderWiringTest.defaultConnectionMatrixMatchesAuthoritativeOrder', () => {
  const store = blankStore();
  upsertProfile(store, {
    id: 'minimax',
    preset: 'minimax',
    label: 'MiniMax',
    baseUrl: 'https://api.minimax.cn/v1',
    models: ['MiniMax-M4'],
    defaultModel: 'MiniMax-M4',
  });
  store.serverModel = 'claude-sonnet-4';

  // 1. default=minimax, signedIn=true, profiles=[minimax] -> minimax (explicit)
  store.default = 'minimax';
  let res = effectiveDefaultConnection(store, true, { serverHost: 'uat.example.com' });
  assert.equal(res.connectionId, 'minimax');
  assert.equal(res.kind, 'direct');
  assert.equal(res.endpointHost, 'api.minimax.cn');
  assert.equal(res.defaultModel, 'MiniMax-M4');
  assert.equal(res.reason, 'explicit');

  // 2. default=server, signedIn=true, profiles=[minimax] -> server (explicit)
  store.default = 'server';
  res = effectiveDefaultConnection(store, true, { serverHost: 'uat.example.com' });
  assert.equal(res.connectionId, 'server');
  assert.equal(res.kind, 'server');
  assert.equal(res.endpointHost, 'uat.example.com');
  assert.equal(res.defaultModel, 'claude-sonnet-4');
  assert.equal(res.reason, 'explicit');

  // 3. default=server, signedIn=false, profiles=[minimax] -> minimax (first_direct, store.default untouched)
  res = effectiveDefaultConnection(store, false, { serverHost: 'uat.example.com' });
  assert.equal(res.connectionId, 'minimax');
  assert.equal(res.kind, 'direct');
  assert.equal(res.reason, 'first_direct');
  assert.equal(store.default, 'server');

  // 4. default=null, signedIn=true, profiles=[minimax] -> minimax (first_direct beats server)
  store.default = null;
  res = effectiveDefaultConnection(store, true, { serverHost: 'uat.example.com' });
  assert.equal(res.connectionId, 'minimax');
  assert.equal(res.reason, 'first_direct');

  // 5. default=null, signedIn=false, profiles=[minimax] -> minimax (first_direct)
  res = effectiveDefaultConnection(store, false);
  assert.equal(res.connectionId, 'minimax');
  assert.equal(res.reason, 'first_direct');

  // 6. default=null, signedIn=true, profiles=[] -> server (signed_in_server)
  const emptyStore = blankStore();
  emptyStore.serverModel = 'claude-sonnet-4';
  res = effectiveDefaultConnection(emptyStore, true, { serverHost: 'uat.example.com' });
  assert.equal(res.connectionId, 'server');
  assert.equal(res.kind, 'server');
  assert.equal(res.reason, 'signed_in_server');

  // 7. default=server, signedIn=false, profiles=[] -> null (none)
  emptyStore.default = 'server';
  res = effectiveDefaultConnection(emptyStore, false);
  assert.equal(res.connectionId, null);
  assert.equal(res.kind, null);
  assert.equal(res.reason, 'none');

  // 8. default=null, signedIn=false, profiles=[] -> null (none)
  emptyStore.default = null;
  res = effectiveDefaultConnection(emptyStore, false);
  assert.equal(res.connectionId, null);
  assert.equal(res.kind, null);
  assert.equal(res.reason, 'none');

  // Legacy active.provider fallback when default is null
  res = effectiveDefaultConnection(store, true, { serverHost: 'uat.example.com', legacyActiveProvider: 'litellm' });
  assert.equal(res.connectionId, 'server');
  assert.equal(res.reason, 'legacy');
});

test('presetMismatch detects disguised profiles and renameProfile organizes ID, default, alias and effort map', () => {
  const store = blankStore();
  upsertProfile(store, {
    id: 'deepseek',
    preset: 'deepseek',
    label: 'Minimax',
    baseUrl: 'https://api.minimax.cn/v1',
    models: ['MiniMax-M4'],
    defaultModel: 'MiniMax-M4',
  }, 'sk-mm-secret');
  store.default = 'deepseek';

  assert.equal(presetMismatch(store.profiles[0]), true);
  assert.equal(presetMismatch({ id: 'custom-vllm', preset: 'custom', type: null, baseUrl: 'https://vllm.local/v1' }), false);

  const renamed = renameProfile(store, 'deepseek', 'minimax', { clearReasoningEffortMap: true, addLegacyAlias: true });
  assert.equal(renamed.id, 'minimax');
  assert.equal(renamed.preset, 'minimax');
  assert.deepEqual(renamed.reasoningEffortMap, {});
  assert.deepEqual(renamed.legacyAliases, ['deepseek']);
  assert.equal(store.default, 'minimax');
  assert.equal(presetMismatch(renamed), false);
  assert.equal(resolveProfile(store, 'deepseek')?.id, 'minimax');

  // Adding a real deepseek profile strips the conflicting legacy alias from minimax (R4).
  const realDeepSeek = upsertProfile(store, {
    id: 'deepseek',
    preset: 'deepseek',
    label: 'DeepSeek',
    baseUrl: 'https://api.deepseek.com/v1',
  }, 'sk-ds-secret');
  assert.equal(realDeepSeek.id, 'deepseek');
  assert.equal(resolveProfile(store, 'deepseek')?.id, 'deepseek');
  assert.deepEqual(store.profiles.find((p) => p.id === 'minimax')?.legacyAliases, []);
});

test('upsertProfile auto-generates unique slug from label when id is omitted', () => {
  const store = blankStore();
  const first = upsertProfile(store, { preset: 'custom', label: 'My Local vLLM', baseUrl: 'http://localhost:8000/v1' });
  const second = upsertProfile(store, { preset: 'custom', label: 'My Local vLLM', baseUrl: 'http://localhost:8001/v1' });
  assert.equal(first.id, 'my-local-vllm');
  assert.equal(second.id, 'my-local-vllm-2');
  assert.equal(slugifyLabel('server', []), 'provider');
});

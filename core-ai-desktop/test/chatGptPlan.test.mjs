// Signing in with a ChatGPT plan, against a server that enforces OpenAI's rules.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readdirSync, readFileSync, statSync, utimesSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import planModule from '../dist/test/chatGptPlan.js';
import accountsModule from '../dist/test/chatGptAccounts.js';
import idTokenModule from '../dist/test/idToken.js';
import endpointsModule from '../dist/test/chatGptEndpoints.js';
import menuModule from '../dist/test/modelMenu.js';
import { startFakeOpenAi } from './fixtures/fakeOpenAi.mjs';

const { ChatGptPlan, parseCatalog } = planModule;
const { ChatGptAccounts } = accountsModule;

async function setup(t, { store = { version: 2, default: null, serverModel: null, profiles: [] }, serverSignedIn = false } = {}) {
  const openAi = await startFakeOpenAi();
  t.after(() => openAi.close());
  const accountsFile = path.join(mkdtempSync(path.join(os.tmpdir(), 'coreai-chatgpt-')), 'chatgpt-plan.json');
  const seen = { reloads: 0, saves: 0 };
  const box = { store };
  const plan = new ChatGptPlan({
    accountsFile, issuer: openAi.issuer, apiUrl: openAi.api, openBrowser: openAi.browse, request: fetch,
    loadStore: () => ({ store: structuredClone(box.store) }),
    saveStore: (next) => { seen.saves += 1; box.store = JSON.parse(JSON.stringify(next)); },
    serverSignedIn: () => serverSignedIn,
    onConnectionChanged: async () => { seen.reloads += 1; },
    onStatus: () => undefined,
  });
  const saved = () => JSON.parse(readFileSync(accountsFile, 'utf8'));
  return { openAi, plan, box, seen, saved, accountsFile, accounts: new ChatGptAccounts(accountsFile) };
}

test('the first sign-in registers the app, proves who answered and creates the connection', async (t) => {
  const { openAi, plan, box, seen, saved, accountsFile } = await setup(t);
  assert.equal((await plan.status()).state, 'signed_out');
  const result = await plan.signIn(null);
  assert.equal(result.ok, true, result.error);
  assert.equal(result.firstUse, true);
  assert.deepEqual(result.status, {
    state: 'signed_in', connectionId: 'chatgpt', models: ['gpt-6.1-sol', 'gpt-6-luna'], modelsError: null,
    accounts: [{ clientId: 'oaiapp_1', email: 'someone@example.com', active: true, signedIn: true }],
  });
  const [query] = openAi.authorizations;
  assert.equal(query.client_id, 'dynamic_agent_client');
  assert.equal(query.agent_name_hint, 'core-ai');
  assert.match(query.redirect_uri, /^http:\/\/127\.0\.0\.1:\d+\/auth\/callback$/);
  assert.match(query.ext_agent_host_id, /^urn:uuid:[0-9a-f-]{36}$/);
  assert.equal(query.code_challenge_method, 'S256');
  assert.ok(query.scope.includes('offline_access') && query.scope.includes('chatgpt.tokens.use.direct'));
  assert.deepEqual(box.store.profiles[0], {
    id: 'chatgpt', protocol: 'chatgpt-plan', preset: null, label: 'ChatGPT plan', baseUrl: openAi.api, models: ['gpt-6.1-sol', 'gpt-6-luna'],
    defaultModel: 'gpt-6.1-sol', reasoningLevels: ['low', 'medium', 'high'],
    modelReasoningLevels: { 'gpt-6.1-sol': ['low', 'medium', 'high', 'xhigh'], 'gpt-6-luna': ['low', 'medium', 'high'] },
    reasoningEffortMap: {}, reasoningEffort: null, legacyAliases: [],
  });
  assert.equal(box.store.default, 'chatgpt', 'the only connection becomes the default');
  assert.equal(seen.reloads, 1);
  assert.equal(saved().hostId, query.ext_agent_host_id);
  if (process.platform !== 'win32') assert.equal(statSync(accountsFile).mode & 0o777, 0o600);
  assert.deepEqual(readdirSync(path.dirname(accountsFile)), ['chatgpt-plan.json'], 'no lock or temporary file stays behind');
  assert.equal(JSON.stringify(box.store).includes('access-'), false, 'tokens stay out of the provider store');
});

test('signing in does not move new chats away from the connection in use', async (t) => {
  const { plan, box } = await setup(t, { serverSignedIn: true });
  await plan.signIn(null);
  assert.equal(box.store.default, 'server');
});

test('signing out ends the session, keeps the registration, and the next sign-in reuses it', async (t) => {
  const { openAi, plan, box, saved } = await setup(t);
  await plan.signIn(null);
  const { refreshToken } = saved().accounts[0];
  const out = await plan.signOut('oaiapp_1');
  assert.equal(out.ok, true);
  assert.equal(out.notice, undefined);
  assert.equal(openAi.revoked[0].token, refreshToken);
  assert.deepEqual(box.store.profiles, []);
  assert.equal(JSON.stringify(saved()).includes('refresh-'), false);
  assert.equal(out.status.state, 'signed_out');

  const again = await plan.signIn('oaiapp_1');
  assert.equal(again.ok, true, again.error);
  assert.equal(again.firstUse, false);
  assert.equal(openAi.authorizations[1].client_id, 'oaiapp_1');
  assert.equal(openAi.authorizations[1].agent_name_hint, undefined);
  assert.equal(openAi.authorizations[1].login_hint, 'someone@example.com');
  assert.equal(openAi.authorizations[1].ext_agent_host_id, openAi.authorizations[0].ext_agent_host_id);
  assert.equal(saved().accounts.length, 1);
});

test('a second account is kept apart, and another person cannot slip into the first one', async (t) => {
  const { openAi, plan, seen, saved } = await setup(t);
  await plan.signIn(null);
  openAi.user = { sub: 'user-2', email: 'other@example.com' };
  const wrong = await plan.signIn('oaiapp_1');
  assert.match(wrong.error, /different account/);
  assert.equal(saved().accounts[0].subject, 'user-1');
  await plan.signIn(null);
  assert.deepEqual((await plan.status()).accounts.map((account) => [account.email, account.active]), [['someone@example.com', false], ['other@example.com', true]]);
  const reloads = seen.reloads;
  await plan.use('oaiapp_1');
  assert.equal((await plan.status()).accounts[0].active, true);
  assert.equal(seen.reloads, reloads + 1, 'engines have to pick up the other token');
  await plan.signOut('oaiapp_1');
  assert.equal((await plan.status()).state, 'signed_out', 'the other account is not used without being asked');
});

test('declining, cancelling and not allowing the plan are told apart', async (t) => {
  const { openAi, plan, box, saved } = await setup(t);
  openAi.decline = true;
  assert.match((await plan.signIn(null)).error, /declined/);
  openAi.decline = false;

  openAi.allowPlan = false;
  const refused = await plan.signIn(null);
  assert.match(refused.error, /did not allow/);
  assert.equal(refused.status.state, 'signed_out');
  assert.equal(saved().accounts[0].refreshToken, undefined);
  assert.deepEqual(box.store.profiles, []);

  const waiting = new ChatGptPlan({ ...plan.options, openBrowser: () => undefined });
  const pending = waiting.signIn(null);
  while ((await waiting.status()).state !== 'signing_in') await new Promise((resolve) => setTimeout(resolve, 5));
  setTimeout(() => waiting.cancelSignIn(), 60);
  assert.match((await pending).error, /cancelled/);
  assert.equal((await waiting.status()).state, 'signed_out');
});

test('an ID token that does not belong to this sign-in is refused', async (t) => {
  const { openAi, plan, saved } = await setup(t);
  for (const [change, message] of [
    [{ aud: 'someone-else' }, /another app/], [{ iss: 'https://evil.test' }, /another issuer/], [{ nonce: 'old' }, /another sign-in/], [{ exp: 1 }, /expired/],
  ]) {
    openAi.tamper = (claims) => ({ ...claims, ...change });
    assert.match((await plan.signIn(null)).error, message);
  }
  assert.deepEqual(saved().accounts, []);
  const unsigned = `${Buffer.from('{"alg":"none"}').toString('base64url')}.${Buffer.from('{}').toString('base64url')}.`;
  assert.throws(() => idTokenModule.verifyIdToken(unsigned, [], { issuer: 'i', clientId: 'c', nonce: 'n' }, Date.now()), /algorithm/);
});

test('many readers renew an expired token once, across processes', async (t) => {
  const { openAi, plan, accountsFile, saved } = await setup(t);
  openAi.lifetime = 60;
  await plan.signIn(null);
  openAi.lifetime = 3600;
  const before = openAi.tokenRequests.length;
  const tokens = await Promise.all(Array.from({ length: 10 }, () => new ChatGptAccounts(accountsFile).accessToken()));
  assert.equal(new Set(tokens).size, 1);
  assert.equal(openAi.tokenRequests.length - before, 1, 'a second renewal would invalidate the first');
  assert.equal(saved().accounts[0].accessToken, tokens[0]);
});

test('a spent refresh token ends the sign-in, an outage does not', async (t) => {
  const { openAi, plan, accounts, saved } = await setup(t);
  await plan.signIn(null);
  const content = saved();
  const endpoint = content.accounts[0].tokenEndpoint;
  await accounts.change((file) => { file.accounts[0].expiresAt = 0; file.accounts[0].tokenEndpoint = `${openAi.issuer}/missing`; });
  await assert.rejects(accounts.accessToken(), /Could not renew/);
  assert.ok(saved().accounts[0].refreshToken);
  await accounts.change((file) => { file.accounts[0].tokenEndpoint = endpoint; file.accounts[0].refreshToken = 'used'; });
  await assert.rejects(accounts.accessToken(), /has ended/);
  assert.equal(saved().accounts[0].refreshToken, undefined);
  assert.equal((await plan.status()).state, 'signed_out');
});

test('a sign-in that ended by itself leaves a connection that can be removed', async (t) => {
  const { plan, box, accounts } = await setup(t);
  await plan.signIn(null);
  await accounts.change((file) => { file.accounts[0].refreshToken = 'used'; });
  await assert.rejects(accounts.accessToken((await accounts.read()).accounts[0].accessToken), /has ended/);
  const status = await plan.status();
  assert.deepEqual([status.state, status.connectionId, status.models], ['signed_out', 'chatgpt', []]);
  assert.equal((await plan.signOut('oaiapp_1')).status.connectionId, null);
  assert.deepEqual(box.store.profiles, []);
});

test('signing out does not wait for OpenAI before it forgets the tokens', async (t) => {
  const { openAi, plan, box, saved, accounts, accountsFile } = await setup(t);
  await plan.signIn(null);
  let answer;
  const revoking = new Promise((reached) => {
    openAi.before = (path) => (path === '/revoke' ? new Promise((resolve) => { answer = resolve; reached(); }) : undefined);
  });
  const out = plan.signOut('oaiapp_1');
  await revoking;
  assert.equal(JSON.stringify(saved()).includes('refresh-'), false);
  assert.deepEqual(box.store.profiles, []);
  assert.equal(existsSync(`${accountsFile}.lock`), false, 'other processes can go on');
  await accounts.hostId();
  answer();
  assert.equal((await out).ok, true);
  assert.equal(openAi.revoked.length, 1);
});

test('signing out while the models are being read does not bring the connection back', async (t) => {
  const { openAi, plan, box, seen } = await setup(t);
  await plan.signIn(null);
  let answer;
  const reading = new Promise((reached) => {
    openAi.before = (path) => (path === '/v1/models' ? new Promise((resolve) => { answer = resolve; reached(); }) : undefined);
  });
  openAi.models = openAi.models.slice(0, 1);
  const refresh = plan.refreshModels();
  await reading;
  await plan.signOut('oaiapp_1');
  const { reloads } = seen;
  answer();
  await refresh;
  assert.deepEqual(box.store.profiles, []);
  assert.equal(seen.reloads, reloads);
});

test('cancelling before the browser opens keeps it closed', async (t) => {
  const { openAi, plan } = await setup(t);
  let opened = 0;
  const waiting = new ChatGptPlan({ ...plan.options, openBrowser: () => { opened += 1; } });
  openAi.before = async (path) => { if (path.startsWith('/.well-known')) waiting.cancelSignIn(); };
  assert.match((await waiting.signIn(null)).error, /cancelled/);
  assert.equal(opened, 0);
});

test('a lock left by a dead process is taken over, by one process only', async (t) => {
  const { openAi, plan, accountsFile } = await setup(t);
  openAi.lifetime = 60;
  await plan.signIn(null);
  openAi.lifetime = 3600;
  const before = openAi.tokenRequests.length;
  writeFileSync(`${accountsFile}.lock`, 'dead process');
  utimesSync(`${accountsFile}.lock`, new Date(Date.now() - 120_000), new Date(Date.now() - 120_000));
  const tokens = await Promise.all(Array.from({ length: 10 }, () => new ChatGptAccounts(accountsFile).accessToken()));
  assert.equal(new Set(tokens).size, 1);
  assert.equal(openAi.tokenRequests.length - before, 1);
  assert.deepEqual(readdirSync(path.dirname(accountsFile)), ['chatgpt-plan.json']);
});

test('a process that lost the lock neither releases it nor overwrites newer tokens', async (t) => {
  const { openAi, plan, accounts, accountsFile, saved } = await setup(t);
  openAi.lifetime = 60;
  await plan.signIn(null);
  const newer = saved();
  Object.assign(newer.accounts[0], { accessToken: 'access-newer', refreshToken: 'refresh-newer', expiresAt: Date.now() + 3_600_000 });
  openAi.before = async (path) => {
    if (path !== '/token') return;
    writeFileSync(accountsFile, JSON.stringify(newer));
    writeFileSync(`${accountsFile}.lock`, 'another process');
  };
  assert.equal(await accounts.accessToken(), 'access-newer');
  assert.equal(saved().accounts[0].refreshToken, 'refresh-newer');
  assert.equal(readFileSync(`${accountsFile}.lock`, 'utf8'), 'another process');
});

test('a failed model list keeps the sign-in and says why; a refused token is renewed first', async (t) => {
  const { openAi, plan, box, seen } = await setup(t);
  openAi.modelsStatus = 403;
  const result = await plan.signIn(null);
  assert.equal(result.ok, true);
  assert.match(result.status.modelsError, /HTTP 403: not available in your region/);
  assert.deepEqual(box.store.profiles, []);
  openAi.modelsStatus = 200;
  openAi.expireAccessTokens();
  await plan.refreshModels();
  assert.equal((await plan.status()).modelsError, null);
  const { saves, reloads } = seen;
  await plan.refreshModels();
  assert.deepEqual([seen.saves, seen.reloads], [saves, reloads], 'an unchanged list restarts nothing');
  box.store.profiles[0].defaultModel = 'gpt-6-luna';
  openAi.models = openAi.models.slice(0, 1);
  await plan.refreshModels();
  assert.equal(box.store.profiles[0].defaultModel, 'gpt-6.1-sol', 'a model that is gone cannot stay the default');
});

test('catalogs without documented thinking levels get the common ones', () => {
  assert.deepEqual(parseCatalog({ models: [{ slug: 'a', visibility: 'list' }, { slug: 'b' }, null] }), { models: ['a'], efforts: ['low', 'medium', 'high'], modelEfforts: {} });
  assert.deepEqual(parseCatalog(null).models, []);
});

test('only a server on this machine can stand in for OpenAI', () => {
  const { loopbackOverride } = endpointsModule;
  assert.equal(loopbackOverride('http://127.0.0.1:99/v1/'), 'http://127.0.0.1:99/v1');
  for (const value of ['https://evil.test', 'http://127.0.0.1.evil.test', 'http://localhost:1', 'nonsense', undefined]) assert.equal(loopbackOverride(value), null);
});

test('the engine is told about an HTTP proxy, and only when one is used first', () => {
  const { httpProxyOf } = endpointsModule;
  assert.equal(httpProxyOf('PROXY 127.0.0.1:7890; DIRECT'), '127.0.0.1:7890');
  assert.equal(httpProxyOf('SOCKS5 127.0.0.1:7891; PROXY proxy.corp:8080'), 'proxy.corp:8080');
  for (const rule of ['DIRECT', 'DIRECT; PROXY a:1', '', 'SOCKS5 127.0.0.1:7891']) assert.equal(httpProxyOf(rule), null, rule);
});

test('the model menu lists every connection, the one in use first', () => {
  const { modelGroups, choiceKey } = menuModule;
  const models = (connectionId, ...names) => names.map((name) => ({ model: name, connectionId, upstreamProvider: connectionId === 'server' ? name.split('-')[0] : undefined }));
  const server = { connectionId: 'server', kind: 'server', label: 'core-ai server', status: 'ready', models: models('server', 'gpt-6.1-sol', 'deepseek-flash') };
  const plan = { connectionId: 'chatgpt', kind: 'direct', label: 'ChatGPT plan', status: 'ready', models: models('chatgpt', 'gpt-6.1-sol') };
  const brief = (groups) => groups.map((group) => [group.label, group.choices.map((choice) => choice.model)]);
  assert.deepEqual(brief(modelGroups([server], 'server', 'deepseek-flash')), [['gpt', ['gpt-6.1-sol']], ['deepseek', ['deepseek-flash']]]);
  assert.deepEqual(brief(modelGroups([plan], 'chatgpt', 'gpt-6.1-sol')), [[null, ['gpt-6.1-sol']]]);
  const both = modelGroups([server, plan], 'chatgpt', 'gpt-6.1-sol');
  assert.deepEqual(brief(both), [['ChatGPT plan', ['gpt-6.1-sol']], ['core-ai server · gpt', ['gpt-6.1-sol']], ['core-ai server · deepseek', ['deepseek-flash']]]);
  const keys = both.flatMap((group) => group.choices).map((choice) => choice.key);
  assert.equal(new Set(keys).size, keys.length, 'the same model on two connections stays two choices');
  assert.ok(keys.includes(choiceKey('chatgpt', 'gpt-6.1-sol')));
  assert.deepEqual(brief(modelGroups([server, plan], 'server', 'retired'))[0], [null, ['retired']]);
  assert.deepEqual(brief(modelGroups([server, { ...plan, status: 'missing' }], 'server', 'deepseek-flash')).length, 2);
});

test('the first page of the picker keeps a few models in place, and the search finds the rest', () => {
  const { choiceKey, findEntry, modelSources, quickModels, rememberPick, searchModels, QUICK_MODELS } = menuModule;
  const plan = { connectionId: 'chatgpt', kind: 'direct', label: 'ChatGPT plan', status: 'ready', defaultModel: 'sol', models: ['sol', 'luna', 'terra', 'astra', 'nova', 'vega'].map((model) => ({ model, connectionId: 'chatgpt' })) };
  const server = { connectionId: 'server', kind: 'server', label: 'core-ai server', status: 'ready', defaultModel: 'flash', models: [{ model: 'flash', connectionId: 'server', upstreamProvider: 'deepseek' }, { model: 'sol', connectionId: 'server', upstreamProvider: 'azure' }] };
  const down = { connectionId: 'other', kind: 'direct', label: 'Other', status: 'degraded', error: 'timed out', models: [] };
  const sources = modelSources([plan, server, down, { ...plan, connectionId: 'gone', status: 'missing' }], 'server', 'flash', new Set());
  assert.deepEqual(sources.map((source) => [source.connectionId, source.entries.length, source.problem]), [['chatgpt', 6, null], ['server', 2, null], ['other', 0, 'timed out']]);
  const key = (model, connection = 'chatgpt') => choiceKey(connection, model);
  const names = (entries) => entries.map((entry) => entry.key.replace('\n', '/'));
  const quick = (active, recent) => quickModels(sources, active, key('sol'), recent);
  assert.deepEqual(names(quick(key('flash', 'server'), [])), ['chatgpt/sol', 'server/flash'], 'what the connections start with');
  assert.deepEqual(names(quick(key('luna'), [])), ['chatgpt/luna', 'chatgpt/sol', 'server/flash'], 'the one in use is always there');

  let recent = rememberPick(quick(key('flash', 'server'), []), sources, key('sol'));
  assert.deepEqual(recent, [key('sol'), key('flash', 'server')]);
  recent = rememberPick(quick(key('sol'), recent), sources, key('flash', 'server'));
  assert.deepEqual(recent, [key('sol'), key('flash', 'server')], 'a listed model stays where it is');
  for (const model of ['luna', 'terra', 'astra', 'nova', 'vega']) recent = rememberPick(quick(recent[0], recent), sources, key(model));
  assert.equal(recent.length, QUICK_MODELS);
  assert.deepEqual(names(quick(key('vega'), recent)), ['chatgpt/vega', 'chatgpt/nova', 'chatgpt/astra', 'chatgpt/terra', 'chatgpt/luna']);
  assert.deepEqual(names(quick(key('sol'), [key('retired'), key('sol')])), ['chatgpt/sol', 'server/flash'], 'a model that is gone takes no place');

  assert.deepEqual(names(searchModels(sources, ' SOL  server ')), ['server/sol']);
  assert.deepEqual(names(searchModels(sources, 'deepseek')), ['server/flash']);
  assert.equal(findEntry(sources, key('retired')), null);
});

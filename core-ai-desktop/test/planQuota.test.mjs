// Plan readings against the shapes the installed CLIs really return (Claude Code 2.1.358, codex-cli
// 0.177.4, agy 1.6.4), with account details removed. No vendor CLI is started here.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import readersModule from '../dist/test/planReaders.js';
import serviceModule from '../dist/test/planQuotaService.js';
import sessionModule from '../dist/test/cliSession.js';
import quotaModule from '../dist/test/planQuota.js';

const { PLAN_READERS } = readersModule;
const { PlanQuotaService } = serviceModule;
const { runCli } = sessionModule;
const { percentLeft, resetText, showsPlan, windowLabel } = quotaModule;

const reader = (id) => PLAN_READERS.find((entry) => entry.id === id);
const ran = (stdout, extra = {}) => ({ code: 0, stdout: typeof stdout === 'string' ? stdout : JSON.stringify(stdout), stderr: '', timedOut: false, ...extra });

// ---------- Claude Code ----------

const claudeLimits = [
  { kind: 'session', group: 'session', percent: 39, resets_at: '2026-12-25T10:50:00+00:00', scope: null, severity: 'normal', is_active: true },
  { kind: 'weekly_all', group: 'weekly', percent: 20, resets_at: '2026-12-28T17:00:00+00:00', scope: null, severity: 'normal', is_active: false },
  { kind: 'weekly_scoped', group: 'weekly', percent: 16, resets_at: null, scope: { model: { display_name: 'Fable' }, surface: null }, severity: 'normal', is_active: false },
];

function claude(rateLimits, account = { loggedIn: true, authMethod: 'claude.ai', subscriptionType: 'max', email: 'private@example.com' }, usage = {}) {
  const calls = [];
  const lines = [{ type: 'system', subtype: 'init' }, { type: 'assistant', usage_report: { session: {}, rate_limits: rateLimits } }, { type: 'result' }];
  const run = async (_file, args) => {
    calls.push(args);
    return args[0] === 'auth' ? ran(account) : ran(lines.map((line) => JSON.stringify(line)).join('\n'), usage);
  };
  return { calls, read: () => reader('claude').read('/bin/claude', run) };
}

test('Claude Code reports every window it was given, scoped ones by name', async () => {
  const { calls, read } = claude({ limits: claudeLimits });
  const reading = await read();
  assert.deepEqual(reading, {
    state: 'ok', tier: 'Max', blocked: false,
    groups: [{ label: null, models: [], windows: [
      { label: '5-hour', usedPercent: 39, resetsAt: Date.parse('2026-12-25T10:50:00Z') },
      { label: 'Weekly · all models', usedPercent: 20, resetsAt: Date.parse('2026-12-28T17:00:00Z') },
      { label: 'Weekly · Fable', usedPercent: 16, resetsAt: null },
    ] }],
  });
  assert.equal(JSON.stringify(reading).includes('private@'), false);
  const usage = calls.find((args) => args[0] === '-p');
  assert.equal(usage[1], '/usage');
  assert.ok(usage.includes('--no-session-persistence') && usage.includes('--safe-mode'));
});

test('Claude Code without windows is told apart: signed out, API key, or a failed lookup', async () => {
  const signedOut = claude(null, { loggedIn: false, authMethod: 'none' });
  assert.deepEqual(await signedOut.read(), { state: 'signed_out' });
  assert.equal(signedOut.calls.length, 1, 'a signed-out account is not asked for its usage');
  assert.deepEqual(await claude(null, { loggedIn: true, authMethod: 'api_key' }).read(), { state: 'no_limits' });
  assert.equal((await claude(null).read()).state, 'error');
});

test('an older Claude Code asks for an update instead of showing nothing', async () => {
  const run = async (_file, args) => args[0] === 'auth' ? ran({ loggedIn: true, authMethod: 'claude.ai' }) : ran('{"type":"result"}');
  const reading = await reader('claude').read('/bin/claude', run);
  assert.equal(reading.state, 'error');
  assert.match(reading.message, /Update it/);
});

// ---------- Codex ----------

function codexRun(answer) {
  const sent = [];
  const run = async (_file, args, _timeout, conversation) => {
    assert.deepEqual(args, ['app-server']);
    const queue = [...conversation.open];
    while (queue.length) {
      const message = JSON.parse(queue.shift());
      sent.push(message.method);
      const replies = message.id === 1
        ? [{ method: 'remoteControl/status/changed', params: {} }, { id: 1, result: { userAgent: 'x' } }]
        : message.id === 2 ? [{ id: 2, ...answer }] : [];
      for (const reply of replies) {
        const next = conversation.onLine(JSON.stringify(reply));
        if (next === 'done') return ran('');
        queue.push(...next);
      }
    }
    return ran('', { code: null, timedOut: true });
  };
  return { sent, read: () => reader('codex').read('/bin/codex', run) };
}

const codexMain = { limitId: 'codex', limitName: null, primary: { usedPercent: 100, windowDurationMins: 10080, resetsAt: 1798339999 }, secondary: null, planType: 'prolite' };

test('Codex keeps the backend verdict and hides internal tier ids', async () => {
  const { sent, read } = codexRun({ result: { ordinaryUsageAllowed: false, rateLimits: codexMain, rateLimitsByLimitId: { codex: codexMain }, accountId: 'acct-private' } });
  const reading = await read();
  assert.deepEqual(sent, ['initialize', 'initialized', 'account/rateLimits/read']);
  assert.deepEqual(reading, {
    state: 'ok', tier: null, blocked: true,
    groups: [{ label: null, models: [], windows: [{ label: 'Weekly', usedPercent: 100, resetsAt: 1798339999000 }] }],
  });
});

test('Codex shows both windows and names additional limits', async () => {
  const main = { limitId: 'codex', planType: 'plus', primary: { usedPercent: 12, windowDurationMins: 300, resetsAt: null }, secondary: { usedPercent: 40, windowDurationMins: 10080, resetsAt: 5 } };
  const extra = { limitId: 'other', limitName: 'Reviews', primary: { usedPercent: 3, windowDurationMins: 1440 }, secondary: null };
  const reading = await codexRun({ result: { ordinaryUsageAllowed: null, rateLimits: main, rateLimitsByLimitId: { codex: main, other: extra } } }).read();
  assert.equal(reading.tier, 'Plus');
  assert.equal(reading.blocked, false);
  assert.deepEqual(reading.groups.map((group) => [group.label, group.windows.map((window) => window.label)]), [[null, ['5-hour', 'Weekly']], ['Reviews', ['Daily']]]);
});

test('Codex errors: signed out is its own state, the rest keep their message', async () => {
  const error = (message) => codexRun({ error: { code: -32600, message } }).read();
  assert.deepEqual(await error('codex account authentication required to read rate limits'), { state: 'signed_out' });
  assert.deepEqual(await error('unknown method'), { state: 'error', message: 'unknown method' });
});

// ---------- Antigravity ----------

const agy = (result) => reader('antigravity').read('/bin/agy', async (_file, args) => {
  assert.deepEqual(args, ['usage', '--json']);
  return result;
});

test('Antigravity turns what is left into what is used, shortest window first', async () => {
  const reading = await agy(ran({ status: 'SUCCESS', command: { name: 'usage', data: { groups: [
    { name: 'Gemini Models', description: 'Models within this group: Gemini Neon, Gemini Carbon', buckets: [
      { id: 'gemini-weekly', name: 'Weekly Limit', window: 'weekly', remaining_fraction: 0.875, reset_time: '2026-12-29T01:42:51Z' },
      { id: 'gemini-5h', name: 'Five Hour Limit', window: '5h', remaining_fraction: 0.25, reset_time: '2026-12-25T11:05:20Z' },
    ] },
    { name: 'Claude and GPT models', buckets: [{ id: '3p-weekly', name: 'Weekly Limit', window: 'weekly', remaining_fraction: 1 }, { id: 'count-only', name: 'Requests' }] },
  ] } } }));
  assert.deepEqual(reading.groups, [
    { label: 'Gemini Models', models: ['Gemini Neon', 'Gemini Carbon'], windows: [
      { label: '5-hour', usedPercent: 75, resetsAt: Date.parse('2026-12-25T11:05:20Z') },
      { label: 'Weekly', usedPercent: 12.5, resetsAt: Date.parse('2026-12-29T01:42:51Z') },
    ] },
    { label: 'Claude and GPT models', models: [], windows: [{ label: 'Weekly', usedPercent: 0, resetsAt: null }] },
  ]);
});

test('Antigravity without quota data is explained', async () => {
  assert.deepEqual(await agy(ran('', { code: 1, stderr: 'Error: Please sign in to view account usage. Launch the CLI without arguments to sign in.\n' })), { state: 'signed_out' });
  assert.deepEqual(await agy(ran({ status: 'SUCCESS', command: { data: {} } })), { state: 'no_limits' });
  assert.deepEqual(await agy(ran('', { code: 1, stderr: 'noise\nError: not available with an API key\n' })), { state: 'error', message: 'Error: not available with an API key' });
  assert.equal((await agy(ran('', { code: null, timedOut: true }))).message, 'It took too long to answer.');
});

// ---------- service ----------

function service(readings, installed = true) {
  const clock = { now: 1_000_000_000_000 };
  let reads = 0;
  const instance = new PlanQuotaService({
    readers: [{ id: 'codex', name: 'Codex', executable: 'codex', signIn: 'codex login', read: async () => { reads++; const next = readings[Math.min(reads, readings.length) - 1]; if (next instanceof Error) throw next; return next; } }],
    resolve: () => installed ? '/bin/codex' : null,
    run: async () => ran(''),
    now: () => clock.now,
  });
  return { instance, clock, reads: () => reads };
}

const good = (usedPercent, resetsAt = null) => ({ state: 'ok', tier: null, blocked: false, groups: [{ label: null, models: [], windows: [{ label: 'Weekly', usedPercent, resetsAt }] }] });

test('a recent reading is reused until it ages, a window resets, or someone refreshes', async () => {
  const start = 1_000_000_000_000;
  const { instance, clock, reads } = service([good(10, start + 120_000), good(0, start + 9e9), good(1, start + 9e9)]);
  await Promise.all([instance.read('codex', false), instance.read('codex', true)]);
  await instance.read('codex', false);
  assert.equal(reads(), 1);
  clock.now += 121_000;
  assert.equal((await instance.read('codex', false)).reading.groups[0].windows[0].usedPercent, 0);
  assert.equal(reads(), 2);
  await instance.read('codex', true);
  assert.equal(reads(), 3);
  clock.now += 301_000;
  await instance.read('codex', false);
  assert.equal(reads(), 4);
});

test('a failed refresh keeps the last good reading for a while and does not retry at once', async () => {
  const { instance, clock, reads } = service([good(10), new Error('offline')]);
  const first = await instance.read('codex', false);
  clock.now += 30 * 60_000;
  const second = await instance.read('codex', false);
  assert.deepEqual([second.reading, second.fetchedAt, second.refreshError], [first.reading, first.fetchedAt, 'offline']);
  await instance.read('codex', false);
  assert.equal(reads(), 2);
  clock.now += 31 * 60_000;
  assert.deepEqual((await instance.read('codex', false)).reading, { state: 'error', message: 'offline' });
});

test('only installed tools are listed, and an unknown plan reads nothing', async () => {
  assert.deepEqual(service([good(1)]).instance.installed(), [{ id: 'codex', name: 'Codex' }]);
  assert.deepEqual(service([good(1)], false).instance.installed(), []);
  assert.equal(await service([good(1)]).instance.read('../codex', true), null);
});

// ---------- process handling ----------

const node = (script, timeout, conversation) => runCli(process.execPath, ['-e', script], timeout, conversation);

test('a one-shot command gets a closed stdin and reports its exit', async () => {
  const result = await node('process.stdin.on("end",()=>{console.log("closed");process.exit(3)}).resume()', 10_000);
  assert.deepEqual([result.code, result.stdout.trim(), result.timedOut], [3, 'closed', false]);
});

test('a server is ended after its answer, even one that ignores a closed stdin', async () => {
  const echo = 'setInterval(()=>{},1e3);process.stdin.on("data",(d)=>process.stdout.write("got "+d))';
  const seen = [];
  const result = await node(echo, 20_000, {
    open: ['one'],
    onLine: (line) => { seen.push(line); return seen.length === 1 ? ['two'] : 'done'; },
  });
  assert.deepEqual(seen, ['got one', 'got two']);
  assert.equal(result.timedOut, false);
});

test('a hung or missing command ends instead of hanging the page', async () => {
  assert.equal((await node('setInterval(()=>{},1e3)', 300)).timedOut, true);
  const missing = await runCli('/nonexistent/tool', [], 1_000);
  assert.equal(missing.code, null);
  assert.match(missing.stderr, /ENOENT/);
});

// ---------- wording ----------

test('a tool is on the page for its plan, not for being installed', () => {
  const ok = { state: 'ok', tier: null, blocked: false, groups: [] };
  for (const known of [true, false]) {
    assert.equal(showsPlan(ok, known), true);
    assert.equal(showsPlan({ state: 'signed_out' }, known), false);
    assert.equal(showsPlan({ state: 'no_limits' }, known), false);
    assert.equal(showsPlan({ state: 'error', message: 'x' }, known), true, 'a failure is said, not hidden');
    assert.equal(showsPlan(null, known), known, 'while it is being read, only a plan seen before holds its place');
  }
});

test('what is left is never rounded into "full" or "empty"', () => {
  assert.deepEqual([0, 0.4, 39, 99.6, 100, 130].map(percentLeft), ['100%', '99%', '61%', '<1%', '0%', '0%']);
  assert.deepEqual([300, 10080, 1440, 4320, 90].map(windowLabel), ['5-hour', 'Weekly', 'Daily', '3-day', '90-minute']);
  const minutes = (count) => resetText(count * 60_000, 0);
  assert.deepEqual([minutes(5), minutes(98), minutes(120), minutes(3 * 1440 + 16 * 60 + 4), resetText(0, 5), resetText(null, 0)],
    ['Resets in 5m', 'Resets in 1h 38m', 'Resets in 2h', 'Resets in 3d 16h', 'Reset, refresh to update', 'Not started']);
});

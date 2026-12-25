// Model calls read from the local records of Claude Code, Codex and Antigravity: every response that
// spent tokens counts exactly once, under the model that served it.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { appendFileSync, mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import ledgerModule from '../dist/test/toolUsageLedger.js';
import clientModule from '../dist/test/toolUsageClient.js';

const { ToolUsageLedger, defaultRoots } = ledgerModule;
const { ToolUsageClient } = clientModule;

const AT = '2026-12-25T08:00:00.000Z';

function harness(t) {
  const home = mkdtempSync(path.join(tmpdir(), 'coreai-tools-'));
  const roots = defaultRoots(home, {});
  const ledger = ToolUsageLedger.open(path.join(home, 'ledger', 'tools.db'));
  t.after(() => {
    ledger.close();
    rmSync(home, { recursive: true, force: true });
  });
  const write = (root, name, lines) => {
    const file = path.join(root, name);
    mkdirSync(path.dirname(file), { recursive: true });
    appendFileSync(file, lines.map((line) => `${typeof line === 'string' ? line : JSON.stringify(line)}\n`).join(''));
    return file;
  };
  const models = (since = null) => ledger.models(since)
    .map((row) => [row.tool, row.model, row.requests, row.inputTokens, row.cachedTokens, row.outputTokens])
    .sort((a, b) => `${a[0]}${a[1]}`.localeCompare(`${b[0]}${b[1]}`));
  return { home, roots, ledger, write, models, scan: () => ledger.scan(roots) };
}

// ---------- Claude Code ----------

function claude(id, output, extra = {}) {
  return {
    parentUuid: null, timestamp: AT, type: 'assistant', uuid: `${id}-${output}`, requestId: `req-${id}`,
    message: { id, model: 'claude-opus-5-6', content: [{ type: 'text', text: 'private' }], usage: { input_tokens: 2, cache_creation_input_tokens: 100, cache_read_input_tokens: 900, output_tokens: output } },
    ...extra,
  };
}

test('Claude Code: one message spread over several lines and copied by a fork counts once, at its final size', async (t) => {
  const h = harness(t);
  h.write(h.roots.claude[0], 'project/a.jsonl', [claude('m1', 5), claude('m1', 5), claude('m1', 80), { type: 'user', message: { content: '"type":"assistant"' } }]);
  h.write(h.roots.claude[0], 'project/a/subagents/agent-b.jsonl', [claude('m2', 7)]);
  h.write(h.roots.claude[0], 'project/fork.jsonl', [claude('m1', 80)]);
  await h.scan();
  assert.deepEqual(h.models(), [['claude', 'claude-opus-5-6', 2, 2004, 1800, 87]]);
});

test('Claude Code: its own placeholder messages are not model calls', async (t) => {
  const h = harness(t);
  const synthetic = claude('m1', 0);
  synthetic.message.model = '<synthetic>';
  h.write(h.roots.claude[0], 'p/a.jsonl', [synthetic, '{"type":"assistant","message":{"usage"', claude('m2', 3)]);
  await h.scan();
  assert.deepEqual(h.models(), [['claude', 'claude-opus-5-6', 1, 1002, 900, 3]]);
});

// ---------- Codex ----------

function codex(id, extra = {}) {
  return {
    timestamp: AT, ordinal: 7, type: 'token_usage_record',
    payload: { thread_id: 'thread', response_id: id, usage: { input_tokens: 1000, cached_input_tokens: 800, output_tokens: 50, reasoning_output_tokens: 20, total_tokens: 1050 }, ...extra },
  };
}
const turn = (model) => ({ timestamp: AT, ordinal: 1, type: 'turn_context', payload: { turn_id: 'x', model, padding: 'p'.repeat(500) } });

test('Codex: records without a model take it from the turn they belong to, across separate scans', async (t) => {
  const h = harness(t);
  const file = h.write(h.roots.codex[0], '2026/09/17/rollout-a.jsonl', [codex('r0'), turn('gpt-old'), codex('r1'), codex('r2')]);
  await h.scan();
  appendFileSync(file, `${JSON.stringify(codex('r3'))}\n${JSON.stringify(turn('gpt-new'))}\n${JSON.stringify(codex('r4'))}\n${JSON.stringify(codex('r5', { model: 'gpt-named' }))}\n`);
  await h.scan();
  assert.deepEqual(h.models(), [
    ['codex', 'gpt-named', 1, 1000, 800, 50],
    ['codex', 'gpt-new', 1, 1000, 800, 50],
    ['codex', 'gpt-old', 3, 3000, 2400, 150],
    ['codex', 'unknown', 1, 1000, 800, 50],
  ]);
});

test('Codex: an archived copy counts once, and usage without a response id still counts', async (t) => {
  const h = harness(t);
  h.write(h.roots.codex[0], '2026/12/25/rollout-a.jsonl', [turn('gpt-6'), codex('r1'), codex(null), { ...codex(null), ordinal: 8 }]);
  h.write(h.roots.codex[1], 'rollout-a.jsonl', [turn('gpt-6'), codex('r1')]);
  await h.scan();
  assert.deepEqual(h.models(), [['codex', 'gpt-6', 3, 3000, 2400, 150]]);
});

// ---------- Antigravity ----------

function varint(value) {
  const bytes = [];
  let rest = value;
  do {
    bytes.push((rest % 128) | (rest >= 128 ? 128 : 0));
    rest = Math.floor(rest / 128);
  } while (rest > 0);
  return Buffer.from(bytes);
}
const num = (field, value) => Buffer.concat([varint(field * 8), varint(value)]);
const blob = (field, value) => {
  const data = Buffer.isBuffer(value) ? value : Buffer.from(value);
  return Buffer.concat([varint(field * 8 + 2), varint(data.length), data]);
};

function generation(step, { input = 100, cached = 900, thinking = 30, answer = 20, output = thinking + answer, id = 'gemini-4-neon', name = 'Gemini 4 Neon (XHigh)' } = {}) {
  const usage = Buffer.concat([num(1, 1535), num(2, input), num(3, output), num(5, cached), num(9, thinking), num(10, answer)]);
  const call = Buffer.concat([num(3, 1535), blob(4, usage), id ? blob(19, id) : Buffer.alloc(0), blob(21, name)]);
  return Buffer.concat([blob(2, varint(step)), blob(4, 'conversation'), blob(1, call)]);
}

function conversation(h, name, generations, seconds = Date.parse(AT) / 1000) {
  const dir = h.roots.antigravity[1];
  mkdirSync(dir, { recursive: true });
  const file = path.join(dir, `${name}.db`);
  rmSync(file, { force: true });
  const db = new DatabaseSync(file);
  db.exec('CREATE TABLE steps (idx integer PRIMARY KEY, metadata blob); CREATE TABLE gen_metadata (idx integer PRIMARY KEY, data blob)');
  generations.forEach((data, index) => {
    db.prepare('INSERT INTO gen_metadata VALUES (?, ?)').run(index, data);
    db.prepare('INSERT INTO steps VALUES (?, ?)').run(index, blob(1, num(1, seconds + index)));
  });
  db.close();
  return dir;
}

test('Antigravity: model ids and token counts are read without touching its folder', async (t) => {
  const h = harness(t);
  const dir = conversation(h, 'c1', [generation(0), generation(1), generation(2, { id: null, name: 'Claude Opus 5.5 (High)' }), generation(3, { input: 0, cached: 0, thinking: 0, answer: 0 })]);
  assert.deepEqual(await h.scan(), { changed: true, unreadable: [] });
  assert.deepEqual(h.models(), [
    ['antigravity', 'Claude Opus 5.5 (High)', 1, 1000, 900, 50],
    ['antigravity', 'gemini-4-neon', 2, 2000, 1800, 100],
  ]);
  assert.deepEqual(h.ledger.models(Date.parse(AT) + 1).map((row) => row.requests).sort(), [1, 1]);
  assert.deepEqual(readdirSync(dir), ['c1.db']);
});

test('Antigravity: a format that stops adding up is reported, not counted', async (t) => {
  const h = harness(t);
  conversation(h, 'broken', [generation(0, { output: 999 })]);
  h.write(h.roots.claude[0], 'p/a.jsonl', [claude('m1', 3)]);
  assert.deepEqual((await h.scan()).unreadable, ['antigravity']);
  assert.deepEqual(h.models().map((row) => row[0]), ['claude']);
});

// ---------- ledger ----------

test('unchanged files are not read again, and deleting a session keeps its counts', async (t) => {
  const h = harness(t);
  h.write(h.roots.claude[0], 'p/a.jsonl', [claude('m1', 3)]);
  assert.equal((await h.scan()).changed, true);
  assert.equal((await h.scan()).changed, false);
  rmSync(h.roots.claude[0], { recursive: true });
  await h.scan();
  assert.equal(h.models().length, 1);
});

test('the period applies to when a response was made', async (t) => {
  const h = harness(t);
  h.write(h.roots.claude[0], 'p/a.jsonl', [claude('old', 1, { timestamp: '2026-01-01T00:00:00Z' }), claude('new', 2)]);
  await h.scan();
  assert.equal(h.models()[0][2], 2);
  assert.equal(h.models(Date.parse('2026-12-01'))[0][2], 1);
});

test('no tool installed is simply empty', async (t) => {
  const h = harness(t);
  assert.deepEqual(await h.scan(), { changed: false, unreadable: [] });
  assert.deepEqual(defaultRoots('/h', { CLAUDE_CONFIG_DIR: '/c', CODEX_HOME: '/x' }).claude, [path.join('/c', 'projects')]);
});

// ---------- client ----------

test('the client starts one worker, matches answers, and recovers when it exits', async () => {
  const workers = [];
  let updates = 0;
  const client = new ToolUsageClient(() => {
    const worker = { sent: [], postMessage: (message) => worker.sent.push(message), onMessage: (listener) => { worker.say = listener; }, onExit: (listener) => { worker.exit = listener; }, kill: () => {} };
    workers.push(worker);
    return worker;
  }, () => { updates++; });
  const first = client.report(1);
  const second = client.report(2);
  assert.equal(workers.length, 1);
  workers[0].say({ id: workers[0].sent[1].id, report: 'second' });
  workers[0].say({ updated: true });
  assert.equal(await second, 'second');
  assert.equal(updates, 1);
  workers[0].exit();
  await assert.rejects(first, /stopped/);
  const third = client.report(3);
  workers[1].say({ id: workers[1].sent[0].id, report: 'third' });
  assert.equal(await third, 'third');
});

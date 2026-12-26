// The usage ledger against real transcript files: what counts, what does not, and what survives.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { appendFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import storeModule from '../dist/test/usageStore.js';
import trackerModule from '../dist/test/usageTracker.js';

const { UsageStore } = storeModule;
const { UsageTracker } = trackerModule;

const NOW = new Date(2026, 11, 25, 15, 0).getTime();
const MINUTE = 60_000;
const DAY = 24 * 60 * MINUTE;

function harness(t, overrides = {}) {
  const home = mkdtempSync(path.join(tmpdir(), 'coreai-usage-'));
  const workspace = path.join(home, 'project');
  const sessions = path.join(home, '.core-ai', 'sessions');
  mkdirSync(path.join(workspace, '.core-ai'), { recursive: true });
  mkdirSync(path.join(sessions, 'project'), { recursive: true });
  writeFileSync(path.join(workspace, '.core-ai', 'workspace.id'), 'ws-1');
  writeFileSync(path.join(sessions, 'workspaces.json'), JSON.stringify({ version: 1, workspaces: { 'ws-1': { dir: 'project', lastPath: workspace } } }));
  const store = UsageStore.open(path.join(home, 'usage.db'));
  let changes = 0;
  const tracker = new UsageTracker({
    store,
    home,
    knownWorkspaces: () => [workspace],
    sessionTitle: (_workspace, sessionId) => `Title of ${sessionId}`,
    isRunning: () => false,
    defaultConnection: () => 'deepseek',
    connectionsOffering: () => [],
    connectionLabel: (id) => ({ deepseek: 'DeepSeek', glm: 'GLM Coding Plan', server: 'core-ai server' })[id] ?? null,
    onChanged: () => { changes++; },
    log: () => {},
    now: () => NOW,
    ...overrides,
  });
  t.after(() => {
    tracker.close();
    rmSync(home, { recursive: true, force: true });
  });
  const file = (sessionId, dir = 'project') => path.join(sessions, dir, `${sessionId}.events.jsonl`);
  return {
    tracker, store, home, workspace, sessions, file,
    changes: () => changes,
    write: (sessionId, lines, dir = 'project') => {
      mkdirSync(path.join(sessions, dir), { recursive: true });
      appendFileSync(file(sessionId, dir), lines.map((line) => `${JSON.stringify(line)}\n`).join(''));
      writeFileSync(path.join(sessions, dir, `${sessionId}.data`), '{}');
    },
  };
}

function start(seq, ts, extra = {}) {
  return { v: 1, seq, ts, turn_id: `t${seq}`, kind: 'turn_start', source: 'user', inputs: [{ text: 'secret prompt' }], model: 'glm-5', ...extra };
}

function complete(turn, ts, extra = {}) {
  return {
    v: 1, seq: turn + 1, ts, turn_id: `t${turn}`, kind: 'turn_complete', output: 'secret answer', cancelled: false,
    duration_ms: 2000, input_tokens: 100, output_tokens: 10, cached_tokens: 60, cost_usd: 0.5, ...extra,
  };
}

function failed(turn, ts, extra = {}) {
  return { v: 1, seq: turn + 1, ts, turn_id: `t${turn}`, kind: 'error', terminal: true, message: 'boom', input_tokens: 40, output_tokens: 0, cost_usd: 0.1, ...extra };
}

test('completed, failed, cancelled and undone turns all count what they spent', async (t) => {
  const h = harness(t);
  h.write('s1', [
    start(1, NOW - 9 * MINUTE), complete(1, NOW - 8 * MINUTE),
    start(3, NOW - 7 * MINUTE), { v: 1, seq: 4, ts: NOW, turn_id: 't3', kind: 'error', message: 'a retry, not the end' }, failed(3, NOW - 6 * MINUTE),
    start(6, NOW - 5 * MINUTE), complete(6, NOW - 4 * MINUTE, { cancelled: true }),
    { v: 1, seq: 8, ts: NOW, kind: 'rewind', to_seq: 6 },
    start(9, NOW - 3 * MINUTE, { source: 'task_note' }), complete(9, NOW - 2 * MINUTE),
  ]);
  const { totals, requests } = await h.tracker.report({ range: '7d' });
  assert.deepEqual(
    [totals.requests, totals.automatic, totals.completed, totals.failed, totals.cancelled, totals.open],
    [4, 1, 2, 1, 1, 0],
  );
  assert.deepEqual([totals.inputTokens, totals.outputTokens, totals.cachedTokens], [340, 30, 180]);
  assert.ok(Math.abs(totals.costUsd - 1.6) < 1e-9);
  assert.deepEqual(requests.map((request) => request.status), ['completed', 'cancelled', 'failed', 'completed']);
  assert.equal(requests[2].durationMs, MINUTE);
  assert.equal(requests[0].title, 'Title of s1');
  assert.equal(requests[0].openable, true);
});

test('turns a fork inherited and subagent threads are not counted twice', async (t) => {
  const h = harness(t);
  h.write('fork', [
    start(1, NOW - 9 * MINUTE, { inherited: true }), complete(1, NOW - 8 * MINUTE, { inherited: true }),
    start(3, NOW - 7 * MINUTE), complete(3, NOW - 6 * MINUTE),
  ]);
  h.write('fork~sub~agent', [start(1, NOW - 5 * MINUTE), complete(1, NOW - 4 * MINUTE)]);
  const { totals } = await h.tracker.report({ range: '7d' });
  assert.deepEqual([totals.requests, totals.inputTokens], [1, 100]);
});

test('turns taken over from another client are not booked as work done now', async (t) => {
  const h = harness(t);
  h.write('s1', [
    start(1, NOW - 9 * MINUTE, { synthetic: true }), complete(1, NOW - 9 * MINUTE, { synthetic: true }),
    start(3, NOW - 7 * MINUTE), complete(3, NOW - 6 * MINUTE),
  ]);
  const { totals } = await h.tracker.report({ range: '7d' });
  assert.deepEqual([totals.requests, totals.inputTokens], [1, 100]);
});

test('a growing transcript is read once, across a half-written line', async (t) => {
  const h = harness(t);
  h.write('s1', [start(1, NOW - 9 * MINUTE)]);
  const line = JSON.stringify(complete(1, NOW - 8 * MINUTE));
  appendFileSync(h.file('s1'), line.slice(0, 40));
  assert.deepEqual((await h.tracker.report({ range: '7d' })).requests.map((request) => request.status), ['unfinished']);
  appendFileSync(h.file('s1'), `${line.slice(40)}\n`);
  const after = await h.tracker.report({ range: '7d' });
  assert.deepEqual([after.totals.requests, after.totals.completed, after.totals.inputTokens], [1, 1, 100]);
  const before = h.changes();
  const again = await h.tracker.report({ range: '7d' });
  assert.deepEqual(again.totals, after.totals);
  assert.equal(h.changes(), before);
});

test('a transcript larger than one read chunk loses nothing', async (t) => {
  const h = harness(t);
  const lines = [];
  for (let turn = 0; turn < 6; turn++) {
    const seq = turn * 10 + 1;
    lines.push(start(seq, NOW - (60 - turn) * MINUTE));
    // Tool output quoting a transcript must not be mistaken for a record of this one.
    lines.push({ v: 1, seq: seq + 1, ts: NOW, turn_id: `t${seq}`, kind: 'tool_result', result: `${JSON.stringify(complete(99, NOW))}${'字'.repeat(130_000)}` });
    lines.push(complete(seq, NOW - (59 - turn) * MINUTE));
  }
  h.write('big', lines);
  const { totals } = await h.tracker.report({ range: '7d' });
  assert.deepEqual([totals.requests, totals.completed, totals.inputTokens], [6, 6, 600]);
});

test('deleting a session keeps its counts but none of its content', async (t) => {
  const h = harness(t);
  h.write('s1', [start(1, NOW - 9 * MINUTE), complete(1, NOW - 8 * MINUTE)]);
  await h.tracker.sync();
  rmSync(h.file('s1'));
  rmSync(path.join(h.sessions, 'project', 's1.data'));
  const { totals, requests } = await h.tracker.report({ range: '7d' });
  assert.equal(totals.inputTokens, 100);
  assert.deepEqual([requests[0].title, requests[0].openable], [null, false]);
  assert.equal(JSON.stringify(h.store.turns(null, null)).includes('secret'), false);
});

test('usage splits by source, then model, and by project, and each split adds up', async (t) => {
  const h = harness(t);
  writeFileSync(path.join(h.sessions, 'project', 'models.json'), JSON.stringify({ picked: { connectionId: 'glm', model: 'glm-5' } }));
  h.write('picked', [
    start(1, NOW - 9 * MINUTE), complete(1, NOW - 8 * MINUTE, { input_tokens: 700 }),
    start(3, NOW - 7 * MINUTE, { model: 'left-behind' }), complete(3, NOW - 6 * MINUTE),
  ]);
  h.write('default', [start(1, NOW - 5 * MINUTE, { model: 'deepseek-chat' }), complete(1, NOW - 4 * MINUTE)]);
  h.write('other', [start(1, NOW - 3 * MINUTE, { model: 'deepseek-chat' }), complete(1, NOW - 2 * MINUTE)], 'elsewhere');
  const report = await h.tracker.report({ range: '7d' });
  // A session that switched models since is not blamed on the default connection.
  assert.deepEqual(report.sources.map((row) => [row.label, row.requests, row.models.map((model) => [model.label, model.requests])]), [
    ['GLM Coding Plan', 1, [['glm-5', 1]]],
    ['DeepSeek', 2, [['deepseek-chat', 2]]],
    [null, 1, [['left-behind', 1]]],
  ]);
  assert.deepEqual(report.projects.map((row) => [row.key, row.label]), [['project', h.workspace], ['elsewhere', null]]);
  for (const rows of [report.sources, report.sources.flatMap((source) => source.models), report.projects, report.buckets]) {
    assert.equal(rows.reduce((sum, row) => sum + row.inputTokens, 0), report.totals.inputTokens);
  }
  const scoped = await h.tracker.report({ range: '7d', project: 'elsewhere' });
  assert.equal(scoped.totals.requests, 1);
  assert.equal(scoped.allProjects.length, 2);
  assert.equal(scoped.requests[0].openable, false);
});

test('an old turn names a connection only when exactly one could have served it', async (t) => {
  const offered = { unique: ['glm'], shared: ['glm', 'deepseek'] };
  const h = harness(t, { connectionsOffering: (model) => offered[model] ?? [] });
  h.write('s1', ['unique', 'shared', 'unknown'].flatMap((model, index) => [
    start(index * 2 + 1, NOW - 2 * DAY + index * MINUTE, { model }), complete(index * 2 + 1, NOW - 2 * DAY + index * MINUTE),
  ]));
  const { requests } = await h.tracker.report({ range: '7d' });
  assert.deepEqual(requests.map((request) => [request.model, request.connection]), [['unknown', null], ['shared', null], ['unique', 'GLM Coding Plan']]);
});

test('the range bounds totals, and tokens without a price are flagged', async (t) => {
  const h = harness(t);
  h.write('s1', [
    start(1, NOW - 40 * DAY), complete(1, NOW - 40 * DAY),
    start(3, NOW - 3 * DAY), complete(3, NOW - 3 * DAY, { cost_usd: 0 }),
    start(5, NOW - MINUTE), complete(5, NOW),
  ]);
  const count = async (range) => (await h.tracker.report({ range })).totals.requests;
  assert.deepEqual([await count('today'), await count('7d'), await count('30d'), await count('all')], [1, 2, 2, 3]);
  const { totals, buckets } = await h.tracker.report({ range: '7d' });
  assert.equal(totals.unpriced, 1);
  assert.deepEqual(buckets.map((bucket) => bucket.requests), [0, 0, 0, 1, 0, 0, 1]);
});

test('only the latest open turn of a running session is running', async (t) => {
  const h = harness(t, { isRunning: (_workspace, sessionId) => sessionId === 's1' });
  h.write('s1', [start(1, NOW - 9 * MINUTE), start(3, NOW - MINUTE)]);
  const { requests, totals } = await h.tracker.report({ range: 'today' });
  assert.deepEqual(requests.map((request) => request.status), ['running', 'unfinished']);
  assert.equal(totals.open, 2);
});

test('concurrent reports share a consistent ledger', async (t) => {
  const h = harness(t);
  h.write('s1', [start(1, NOW - 9 * MINUTE), complete(1, NOW - 8 * MINUTE)]);
  const reports = await Promise.all(Array.from({ length: 5 }, () => h.tracker.report({ range: '7d', requestLimit: 1 })));
  assert.deepEqual(reports.map((report) => report.totals.requests), [1, 1, 1, 1, 1]);
});

import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import ledgerModule from '../dist/test/runLedger.js';
import resumerModule from '../dist/test/runResumer.js';

const { RunLedger } = ledgerModule;
const { RunResumer, CONTINUE_CAPABILITY } = resumerModule;
const DAY = 24 * 60 * 60 * 1000;
const [A, B] = [path.resolve('/projects/a'), path.resolve('/projects/b')];

function fixture(t, options = {}) {
  const dir = mkdtempSync(path.join(os.tmpdir(), 'run-resumer-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const clock = { now: 10 * DAY };
  const ledger = new RunLedger({ file: path.join(dir, 'runs.json'), now: () => clock.now });
  const seen = { calls: [], started: [], reports: [], continued: [], settled: 0, sleeps: [] };
  const resumer = new RunResumer({
    ledger,
    enabled: () => true,
    workspaceExists: () => true,
    startEngine: async (workspace) => { seen.started.push(workspace); return [CONTINUE_CAPABILITY]; },
    callEngine: async (workspace, method, params) => {
      seen.calls.push([workspace, method, params.sessionId, params.taskRunId]);
      return { status: 'continued', taskRun: { taskRunId: `next-${params.taskRunId}`, runGeneration: 1 } };
    },
    sessionTitle: (_workspace, sessionId) => `title ${sessionId}`,
    onContinued: (run) => { seen.continued.push(run); },
    onReport: (report) => seen.reports.push(report),
    onSettled: () => { seen.settled += 1; },
    log: () => undefined,
    now: () => clock.now,
    sleep: async (ms) => { seen.sleeps.push(ms); clock.now += ms; },
    ...options,
  });
  const cutOff = (workspace, sessionId) => ledger.onEngineEvent(workspace, 'session/lifecycle', {
    sessionId, event: { type: 'task_run.state_changed', task_run_id: `run-${sessionId}`, state: 'running', execution_id: 't' },
  });
  return { ledger, resumer, seen, clock, cutOff };
}

test('continues every leftover run, one workspace after the other, and reports it once', async (t) => {
  const { ledger, resumer, seen, cutOff } = fixture(t);
  cutOff(A, 's1'); cutOff(B, 's2'); cutOff(A, 's3');
  await resumer.resume(ledger.list());
  assert.deepEqual(seen.started, [A, B]);
  assert.deepEqual(seen.calls.map((call) => call[2]), ['s1', 's3', 's2']);
  assert.equal(seen.reports.length, 1);
  assert.deepEqual(resumer.lastReport().continued.map((run) => run.title), ['title s1', 'title s3', 'title s2']);
  assert.equal(seen.continued[0].interruptedRunId, 'run-s1');
  assert.equal(seen.continued[0].taskRunId, 'next-run-s1');
  assert.deepEqual(ledger.list(), []);
  assert.equal(seen.settled, 1);
});

test('leaves work alone that is a day old, switched off, or without a workspace', async (t) => {
  for (const [name, options, age] of [
    ['old', {}, DAY + 1],
    ['off', { enabled: () => false }, 0],
    ['gone', { workspaceExists: () => false }, 0],
  ]) {
    const { ledger, resumer, seen, clock, cutOff } = fixture(t, options);
    cutOff(A, 's1');
    clock.now += age;
    await resumer.resume(ledger.list());
    assert.deepEqual([name, seen.started, seen.reports, ledger.list()], [name, [], [], []]);
  }
});

test('waits for the previous engine to release the workspace', async (t) => {
  let attempts = 0;
  const { ledger, resumer, seen, cutOff } = fixture(t, {
    startEngine: async () => {
      attempts += 1;
      if (attempts < 3) throw new Error('another core-ai engine is already running');
      return [CONTINUE_CAPABILITY];
    },
  });
  cutOff(A, 's1');
  await resumer.resume(ledger.list());
  assert.equal(attempts, 3);
  assert.equal(seen.reports[0].continued.length, 1);
});

test('waits until the MCP servers have settled, but not forever', async (t) => {
  let polls = 0;
  const states = ['CONNECTING', 'NOT_CONNECTED', 'FAILED'];
  const { ledger, resumer, seen, cutOff } = fixture(t, {
    startEngine: async () => [CONTINUE_CAPABILITY, 'mcp_management_v1'],
    callEngine: async (_workspace, method) => {
      if (method !== 'mcp/status') return { status: 'continued', taskRun: {} };
      return { servers: [{ state: 'CONNECTED' }, { state: states[Math.min(polls++, 2)] }] };
    },
  });
  cutOff(A, 's1');
  await resumer.resume(ledger.list());
  assert.equal(polls, 3);
  assert.equal(seen.reports[0].continued.length, 1);
});

test('the engine has the last word, and an engine that cannot continue is not asked', async (t) => {
  const skipped = fixture(t, { callEngine: async () => ({ status: 'skipped', reason: 'superseded' }) });
  skipped.cutOff(A, 's1');
  await skipped.resumer.resume(skipped.ledger.list());
  assert.deepEqual([skipped.seen.reports, skipped.ledger.list()], [[], []]);

  const old = fixture(t, { startEngine: async () => ['transcript'] });
  old.cutOff(A, 's1');
  await old.resumer.resume(old.ledger.list());
  assert.deepEqual([old.seen.calls, old.ledger.list()], [[], []]);
});

test('keeps a run for the next launch when it fails, three launches at most', async (t) => {
  const { ledger, resumer, seen, cutOff } = fixture(t, { callEngine: async () => { throw new Error('session is in use'); } });
  cutOff(A, 's1');
  for (const left of [1, 1, 0]) {
    await resumer.resume(ledger.list());
    assert.equal(ledger.list().length, left);
  }
  assert.equal(seen.reports.length, 3);
  assert.equal(seen.reports[0].failed[0].error, 'session is in use');
});

test('does not retry an answer that cannot change', async (t) => {
  const { ledger, resumer, cutOff } = fixture(t, {
    callEngine: async () => { throw Object.assign(new Error('not trusted'), { data: { code: 'TRUST_REQUIRED' } }); },
  });
  cutOff(A, 's1');
  await resumer.resume(ledger.list());
  assert.deepEqual(ledger.list(), []);
});

test('a message the user sent meanwhile wins over the old run', async (t) => {
  const context = fixture(t, {
    startEngine: async () => {
      context.ledger.onEngineEvent(A, 'session/lifecycle', {
        sessionId: 's1', event: { type: 'task_run.registered', task_run_id: 'typed', state: 'registered' },
      });
      return [CONTINUE_CAPABILITY];
    },
  });
  context.cutOff(A, 's1');
  await context.resumer.resume(context.ledger.list());
  assert.deepEqual(context.seen.calls, []);
  assert.deepEqual(context.ledger.list().map((run) => run.taskRunId), ['typed']);
});

test('quitting again in the middle of a pass keeps the rest for the next launch', async (t) => {
  const context = fixture(t, { startEngine: async () => { context.resumer.stop(); throw new Error('shutting down'); } });
  context.cutOff(A, 's1');
  await context.resumer.resume(context.ledger.list());
  assert.deepEqual([context.ledger.list().length, context.ledger.list()[0].attempts, context.seen.settled], [1, 0, 0]);
});

test('an engine restart inside the app continues what it cut off, once for several stops', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const { resumer, seen, cutOff } = fixture(t);
  resumer.engineStopped(A);
  cutOff(A, 's1');
  resumer.engineStopped(A);
  resumer.engineStopped(A);
  t.mock.timers.tick(1_500);
  t.mock.timers.reset();
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.deepEqual(seen.calls.map((call) => call[2]), ['s1']);
});

test('work the new engine started meanwhile stays in the ledger', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const { ledger, resumer, seen, cutOff } = fixture(t);
  cutOff(A, 's1');
  resumer.engineStopped(A);
  cutOff(A, 'typed-after-restart');
  t.mock.timers.tick(1_500);
  t.mock.timers.reset();
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.deepEqual(seen.calls.map((call) => call[2]), ['s1']);
  assert.deepEqual(ledger.list().map((run) => run.sessionId), ['typed-after-restart']);
});

test('a run the engine reports as working keeps its entry', async (t) => {
  const { ledger, resumer, seen, cutOff } = fixture(t, { callEngine: async () => ({ status: 'skipped', reason: 'running' }) });
  cutOff(A, 's1');
  await resumer.resume(ledger.list());
  assert.deepEqual([ledger.list().length, seen.reports], [1, []]);
});

test('says nothing about a session the user deleted', async (t) => {
  const { ledger, resumer, seen, cutOff } = fixture(t, {
    callEngine: async () => { throw Object.assign(new Error('session not found'), { data: { code: 'SESSION_NOT_FOUND' } }); },
  });
  cutOff(A, 's1');
  await resumer.resume(ledger.list());
  assert.deepEqual([ledger.list(), seen.reports], [[], []]);
});

test('a leftover gives way when the session is busy with something else', async (t) => {
  const { ledger, resumer, cutOff } = fixture(t, { callEngine: async () => ({ status: 'skipped', reason: 'running' }) });
  cutOff(A, 's1');
  ledger.engineStopped(A);
  await resumer.resume(ledger.list());
  assert.deepEqual(ledger.list(), []);
});

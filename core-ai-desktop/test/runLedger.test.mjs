import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import ledgerModule from '../dist/test/runLedger.js';

const { RunLedger, CHANNEL_REQUEST_PREFIX } = ledgerModule;
const WS = path.resolve('/projects/one');

function fixture(t) {
  const dir = mkdtempSync(path.join(os.tmpdir(), 'run-ledger-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const file = path.join(dir, 'nested', 'active-runs.json');
  const clock = { now: 1_000 };
  return { file, clock, open: () => new RunLedger({ file, now: () => clock.now }) };
}

function lifecycle(ledger, sessionId, runId, event) {
  ledger.onEngineEvent(WS, 'session/lifecycle', { sessionId, event: { type: 'task_run.state_changed', task_run_id: runId, ...event } });
}
const running = { state: 'running', execution_id: 'turn-1' };

test('a working run is on disk before anything else happens, so a crash cannot lose it', (t) => {
  const { open } = fixture(t);
  lifecycle(open(), 's1', 'r1', running);
  assert.deepEqual(open().list().map((run) => [run.workspace, run.sessionId, run.taskRunId]), [[WS, 's1', 'r1']]);
});

test('keeps a run the engine shutdown cut off and forgets every other ending', (t) => {
  const { open } = fixture(t);
  const ledger = open();
  const end = (sessionId, outcome, reason) => lifecycle(ledger, sessionId, `r-${sessionId}`, { type: 'task_run.ended', outcome, reason });
  for (const id of ['quit', 'done', 'stopped', 'failed']) lifecycle(ledger, id, `r-${id}`, running);
  end('quit', 'interrupted', 'session_closed');
  end('done', 'returned', 'required_work_settled_and_processing_finished');
  end('stopped', 'interrupted', 'user_cancelled');
  end('failed', 'failed', 'boom');
  assert.deepEqual(open().list().map((run) => run.sessionId), ['quit']);
});

test('a turn in flight counts even while the run still says cancelled from an earlier stop', (t) => {
  const ledger = fixture(t).open();
  lifecycle(ledger, 's1', 'r1', running);
  lifecycle(ledger, 's1', 'r1', { state: 'awaiting_async', root_disposition: 'cancelled' });
  assert.equal(ledger.list().length, 0);
  lifecycle(ledger, 's1', 'r1', { ...running, root_disposition: 'cancelled' });
  assert.equal(ledger.list().length, 1);
});

test('ignores queued runs, runs waiting for the user, IM runs and late states of an ended run', (t) => {
  const ledger = fixture(t).open();
  lifecycle(ledger, 's1', 'queued', { state: 'queued' });
  lifecycle(ledger, 's2', 'attention', { state: 'needs_attention' });
  lifecycle(ledger, 's3', 'im', { ...running, request_id: `${CHANNEL_REQUEST_PREFIX}msg-1` });
  lifecycle(ledger, 's4', 'gone', running);
  lifecycle(ledger, 's4', 'gone', { type: 'task_run.ended', outcome: 'returned' });
  lifecycle(ledger, 's4', 'gone', { state: 'awaiting_async' });
  assert.deepEqual(ledger.list(), []);
});

test('a newer run replaces the unfinished one, and settling the old one leaves it alone', (t) => {
  const ledger = fixture(t).open();
  lifecycle(ledger, 's1', 'r1', running);
  const [old] = ledger.list();
  lifecycle(ledger, 's1', 'r2', running);
  assert.equal(ledger.holds(old), false);
  ledger.settle(old);
  assert.equal(ledger.recordFailure(old), 0);
  assert.deepEqual(ledger.list().map((run) => run.taskRunId), ['r2']);
});

test('heartbeats keep the age of a silent run honest without writing every time', (t) => {
  const { file, clock, open } = fixture(t);
  const ledger = open();
  lifecycle(ledger, 's1', 'r1', running);
  clock.now += 120_000;
  ledger.onEngineEvent(WS, 'engine/heartbeat', {});
  assert.equal(JSON.parse(readFileSync(file, 'utf8')).runs[0].lastActiveAt, 121_000);
  clock.now += 10_000;
  ledger.onEngineEvent(WS, 'engine/heartbeat', {});
  assert.equal(JSON.parse(readFileSync(file, 'utf8')).runs[0].lastActiveAt, 121_000);
  assert.equal(ledger.list()[0].lastActiveAt, 131_000);
});

test('a damaged file starts empty', (t) => {
  const { file, open } = fixture(t);
  lifecycle(open(), 's1', 'r1', running);
  writeFileSync(file, '{"version":1,"runs":[null,{"workspace":"/x"},');
  assert.deepEqual(open().list(), []);
});

test('an interrupted run grows old even while its workspace has an engine', (t) => {
  const { clock, open } = fixture(t);
  const ledger = open();
  lifecycle(ledger, 's1', 'r1', running);
  ledger.engineStopped(WS);
  clock.now += 5_000_000;
  ledger.onEngineEvent(WS, 'engine/heartbeat', {});
  assert.equal(ledger.list()[0].lastActiveAt, 1_000);

  const reloaded = open();
  reloaded.onEngineEvent(WS, 'engine/heartbeat', {});
  assert.equal(reloaded.list()[0].lastActiveAt, 1_000, 'left over from the last launch');
});

test('a deleted session leaves nothing behind', (t) => {
  const ledger = fixture(t).open();
  lifecycle(ledger, 's1', 'r1', running);
  lifecycle(ledger, 's1', 'r1', { type: 'task_run.ended', outcome: 'interrupted', reason: 'session_deleted' });
  assert.deepEqual(ledger.list(), []);
});

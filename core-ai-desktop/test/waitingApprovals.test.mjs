import test from 'node:test';
import assert from 'node:assert/strict';
import approvalsModule from '../dist/test/WaitingApprovals.js';

const { WaitingApprovals } = approvalsModule;

function fixture() {
  let changes = 0;
  const approvals = new WaitingApprovals(() => { changes += 1; });
  const event = (workspace, fields) => approvals.onEngineEvent(workspace, 'session/event', { event: { sessionId: 's1', ...fields } });
  return { approvals, event, changes: () => changes, ask: (workspace) => event(workspace, { type: 'tool_approval_request', callId: 'c1', toolName: 'run_bash_command' }) };
}

test('remembers the requests of every workspace', () => {
  const { approvals, ask, changes } = fixture();
  ask('/a');
  ask('/b');
  assert.deepEqual(approvals.list().map((item) => [item.workspace, item.sessionId, item.toolName]),
    [['/a', 's1', 'run_bash_command'], ['/b', 's1', 'run_bash_command']]);
  assert.equal(changes(), 2);
});

test('forgets a request once its call, its turn or its engine is over', () => {
  for (const settle of [
    ({ event }) => event('/a', { type: 'tool_result', callId: 'c1' }),
    ({ event }) => event('/a', { type: 'turn_complete' }),
    ({ event }) => event('/a', { type: 'error' }),
    ({ event }) => event('/a', { type: 'status_change', status: 'IDLE' }),
    ({ approvals }) => approvals.answering('/a', 's1', 'c1')(),
    ({ approvals }) => approvals.sessionDeleted('/a', 's1'),
    ({ event }) => event('/a', { type: 'tool_approval_resolved', callId: 'c1', decision: 'DENY' }),
    ({ approvals }) => approvals.engineStopped('/a'),
  ]) {
    const state = fixture();
    state.ask('/a');
    settle(state);
    assert.deepEqual(state.approvals.list(), []);
    settle(state);
    assert.equal(state.changes(), 2, 'told once that it is gone');
  }
});

test('other activity leaves a request waiting', () => {
  const { approvals, event, ask } = fixture();
  ask('/a');
  event('/a', { type: 'tool_result', callId: 'another' });
  event('/a', { type: 'status_change', status: 'RUNNING' });
  event('/b', { type: 'turn_complete' });
  approvals.engineStopped('/b');
  approvals.onEngineEvent('/a', 'session/lifecycle', { type: 'run_ended' });
  assert.equal(approvals.list().length, 1);
});

const subagentAsks = (event, name, callId = `call-${name}`) => {
  event('/a', { type: 'tool_start', callId, taskId: `sa-${name}`, toolName: 'run_bash_command' });
  event('/a', { type: 'tool_approval_request', callId, taskId: `sa-${name}`, taskName: `job ${name}`, toolName: 'run_bash_command', arguments: '{"command":"ls"}' });
};
const names = (approvals) => approvals.list().map((approval) => approval.taskName);

test('parallel subagents: every request waits for its own answer, oldest first', () => {
  const { approvals, event } = fixture();
  subagentAsks(event, 'A');
  subagentAsks(event, 'B');
  assert.deepEqual(names(approvals), ['job A', 'job B']);
  assert.equal(new Set(approvals.list().map((approval) => approval.id)).size, 2);

  approvals.answering('/a', 's1', 'call-A')();
  assert.deepEqual(names(approvals), ['job B']);
});

test('background subagent: its request outlives the main turn', () => {
  const { approvals, event, ask } = fixture();
  ask('/a');
  subagentAsks(event, 'A');
  event('/a', { type: 'turn_complete' });
  event('/a', { type: 'status_change', status: 'IDLE' });
  event('/a', { type: 'error' });
  assert.deepEqual(names(approvals), ['job A'], 'the main agent cannot wait after its turn, the subagent can');

  event('/a', { type: 'tool_approval_resolved', callId: 'call-A', taskId: 'sa-A', decision: 'DENY' });
  assert.deepEqual(approvals.list(), []);
});

test('two subagents using the same call id are answered separately', () => {
  const { approvals, event } = fixture();
  subagentAsks(event, 'A', 'functions.bash:0');
  subagentAsks(event, 'B', 'functions.bash:0');

  approvals.answering('/a', 's1', 'functions.bash:0')();
  assert.deepEqual(names(approvals), ['job B']);
  event('/a', { type: 'tool_approval_resolved', callId: 'functions.bash:0', taskId: 'sa-A', decision: 'APPROVE' });
  event('/a', { type: 'tool_result', callId: 'functions.bash:0', taskId: 'sa-A' });
  assert.deepEqual(names(approvals), ['job B']);
});

test('a request that arrives under the same call id before the answer is confirmed keeps waiting', () => {
  const { approvals, event } = fixture();
  subagentAsks(event, 'A', 'functions.bash:0');

  const confirmed = approvals.answering('/a', 's1', 'functions.bash:0');
  event('/a', { type: 'tool_approval_resolved', callId: 'functions.bash:0', taskId: 'sa-A', decision: 'APPROVE' });
  subagentAsks(event, 'B', 'functions.bash:0');
  confirmed();
  assert.deepEqual(names(approvals), ['job B']);
});

// Engine 2.0.115 names no subagent in its requests and does not announce that a request is over.
function engine2115() {
  const { approvals, event } = fixture();
  const launch = (name) => {
    event('/a', { type: 'tool_start', callId: `task-${name}`, toolName: 'task', arguments: JSON.stringify({ description: `job ${name}` }) });
  };
  const ask = (name) => {
    event('/a', { type: 'tool_start', callId: `call-${name}`, taskId: `sa-${name}`, parentCallId: `task-${name}`, toolName: 'run_bash_command' });
    event('/a', { type: 'tool_approval_request', callId: `call-${name}`, toolName: 'run_bash_command' });
  };
  return { approvals, event, launch, ask };
}

test('engine 2.0.115: background requests are named and outlive the turn until their agent ends', () => {
  const { approvals, event, launch, ask } = engine2115();
  for (const name of ['A', 'B']) {
    launch(name);
    event('/a', { type: 'tool_result', callId: `task-${name}`, toolName: 'task', taskId: `sa-${name}`, status: 'async_launched' });
  }
  ask('A');
  ask('B');
  event('/a', { type: 'turn_complete' });
  assert.deepEqual(approvals.list().map((approval) => [approval.taskId, approval.taskName]), [['sa-A', 'job A'], ['sa-B', 'job B']]);

  event('/a', { type: 'task_status', taskId: 'sa-A', status: 'failed' });
  assert.deepEqual(names(approvals), ['job B'], 'an expired request goes with its subagent');
  event('/a', { type: 'tool_result', callId: 'call-B', taskId: 'sa-B', status: 'success' });
  assert.deepEqual(approvals.list(), []);
});

test('engine 2.0.115: a foreground subagent takes its request with it', () => {
  const { approvals, event, launch, ask } = engine2115();
  launch('A');
  ask('A');
  event('/a', { type: 'tool_result', callId: 'unrelated', status: 'success' });
  assert.deepEqual(names(approvals), ['job A']);
  event('/a', { type: 'tool_result', callId: 'task-A', toolName: 'task', status: 'failure' });
  assert.deepEqual(approvals.list(), []);
});

test('syncFromOpenState restores missing approvals without duplicating or resurrecting settled ones', () => {
  const { approvals, event } = fixture();
  const revBefore = approvals.revision();

  // Live request arrives and stays active.
  event('/a', { type: 'tool_approval_request', callId: 'live-1', toolName: 'write_file' });
  const liveId = approvals.list()[0].id;

  // Another request arrives and is answered before the snapshot arrives.
  event('/a', { type: 'tool_approval_request', callId: 'settled-1', toolName: 'edit_file' });
  event('/a', { type: 'tool_approval_resolved', callId: 'settled-1', decision: 'APPROVE' });

  approvals.syncFromOpenState('/a', 's1', [
    { callId: 'live-1', toolName: 'write_file' },
    { callId: 'settled-1', toolName: 'edit_file' },
    { callId: 'missed-1', toolName: 'run_bash_command', arguments: '{"command":"ls"}' },
  ], revBefore);

  assert.deepEqual(approvals.list().map((item) => item.callId), ['live-1', 'missed-1']);
  assert.equal(approvals.list()[0].id, liveId, 'existing live approval keeps its id so button arming is preserved');
});

test('syncFromOpenState before live event dedupes and keeps older snapshot items ahead of newer live items', () => {
  const { approvals, event, changes } = fixture();
  const revBefore = approvals.revision();

  approvals.syncFromOpenState('/a', 's1', [
    { callId: 'snap-1', approval_id: 'aid-1', toolName: 'edit_file' },
  ], revBefore);
  const countAfterSync = changes();
  assert.deepEqual(approvals.list().map((item) => [item.callId, item.approvalId]), [['snap-1', 'aid-1']]);

  // Late live event for the same approval does not duplicate or re-fire onChange.
  event('/a', { type: 'tool_approval_request', callId: 'snap-1', approval_id: 'aid-1', toolName: 'edit_file' });
  assert.equal(approvals.list().length, 1);
  assert.equal(changes(), countAfterSync);

  // Newer live item arrives while an even older snapshot item is restored: snapshot order stays first.
  const revBeforeSecond = approvals.revision();
  event('/a', { type: 'tool_approval_request', callId: 'live-2', approval_id: 'aid-2', toolName: 'write_file' });
  approvals.syncFromOpenState('/a', 's1', [
    { callId: 'older-0', approval_id: 'aid-0', toolName: 'run_bash_command' },
    { callId: 'snap-1', approval_id: 'aid-1', toolName: 'edit_file' },
  ], revBeforeSecond);
  assert.deepEqual(approvals.list().map((item) => item.callId), ['older-0', 'snap-1', 'live-2']);

  // Answering by approvalId settles only the matching entry.
  approvals.answering('/a', 's1', 'snap-1', 'aid-1')();
  assert.deepEqual(approvals.list().map((item) => item.callId), ['older-0', 'live-2']);
});

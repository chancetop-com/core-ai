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
    ({ approvals }) => approvals.answered('/a', 's1'),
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

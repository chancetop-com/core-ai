import { test } from 'node:test';
import assert from 'node:assert/strict';
import notifierModule from '../dist/test/approvalNotifier.js';

const { ApprovalNotifier } = notifierModule;

function approval(id, overrides = {}) {
  return {
    id,
    workspace: '/work',
    workspaceKey: '/work',
    sessionId: 's1',
    callId: `call-${id}`,
    toolName: 'edit_file',
    arguments: null,
    suggestedPattern: null,
    taskId: null,
    taskName: null,
    ...overrides,
  };
}

test('notifies immediately, flashes frame, and bounces dock when unfocused', () => {
  const alerts = [];
  const flashes = [];
  let bounces = 0;
  let focused = false;
  const notifier = new ApprovalNotifier({
    isWindowFocused: () => focused,
    notify: (alert) => alerts.push(alert),
    flashFrame: (flag) => flashes.push(flag),
    bounceDock: () => { bounces += 1; },
  });

  notifier.update([approval(1, { toolName: 'write_file' })]);
  assert.equal(alerts.length, 1);
  assert.equal(alerts[0].title, 'Approval needed');
  assert.equal(alerts[0].body, 'write_file needs your approval');
  assert.deepEqual(flashes, [true]);
  assert.equal(bounces, 1);

  // Same approval repeated does not re-notify.
  notifier.update([approval(1, { toolName: 'write_file' })]);
  assert.equal(alerts.length, 1);

  // Focusing the window stops flashing.
  focused = true;
  notifier.onWindowFocus();
  assert.deepEqual(flashes, [true, false]);
  notifier.dispose();
});

test('alerts after blur delay when user switches away from a waiting approval', async () => {
  const alerts = [];
  const flashes = [];
  let focused = true;
  const notifier = new ApprovalNotifier({
    isWindowFocused: () => focused,
    notify: (alert) => alerts.push(alert),
    flashFrame: (flag) => flashes.push(flag),
    blurDelayMs: 25,
  });

  notifier.update([approval(1, { toolName: 'edit_file' }), approval(2, { toolName: 'run_bash_command' })]);
  assert.equal(alerts.length, 0, 'focused window does not pop an OS notification');

  focused = false;
  notifier.onWindowBlur();
  await new Promise((resolve) => setTimeout(resolve, 60));

  assert.equal(alerts.length, 1);
  assert.equal(alerts[0].body, 'edit_file needs your approval (+1 more)');
  assert.deepEqual(flashes, [true]);

  notifier.update([]);
  assert.deepEqual(flashes, [true, false]);
  notifier.dispose();
});

test('never leaks model-generated taskName or free-text toolName into OS notification body', () => {
  const alerts = [];
  const notifier = new ApprovalNotifier({
    isWindowFocused: () => false,
    notify: (alert) => alerts.push(alert),
    flashFrame: () => undefined,
  });

  notifier.update([
    approval(1, {
      taskId: 'sa-1',
      taskName: 'Export Acme Corp Q4 payroll CSV',
      toolName: 'run_bash_command',
    }),
  ]);
  assert.equal(alerts.length, 1);
  assert.equal(alerts[0].body, 'Subagent · run_bash_command needs your approval');
  assert.doesNotMatch(alerts[0].body, /Acme Corp|payroll/i);

  notifier.update([
    approval(2, {
      toolName: 'Modify secret customer contract.docx\nsecond line',
    }),
  ]);
  assert.equal(alerts.length, 2);
  assert.equal(alerts[1].body, 'A tool needs your approval');
  assert.doesNotMatch(alerts[1].body, /contract|secret/i);
  notifier.dispose();
});

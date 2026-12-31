// OS-native session-completion notifications: visibility gating, deduplication, click routing, and formatting.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import systemNotifierModule from '../dist/test/systemNotifier.js';

const { SystemNotifier, formatSystemNotice } = systemNotifierModule;

function makeNotifier(overrides = {}) {
  const shown = [];
  const opened = [];
  const logs = [];
  const options = {
    isEnabled: () => true,
    isWindowActive: () => false,
    sessionTitle: () => 'Fix build',
    notify: (notice, onClick) => {
      shown.push({ notice, onClick });
    },
    openSession: (workspace, sessionId) => {
      opened.push({ workspace, sessionId });
    },
    log: (line) => logs.push(line),
    ...overrides,
  };
  return { notifier: new SystemNotifier(options), shown, opened, logs };
}

test('skips notification when the window is active', () => {
  const { notifier, shown } = makeNotifier({ isWindowActive: () => true });
  notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'turn_complete', cancelled: false, turn_id: 't1', duration_ms: 1_200, output: 'All green' },
  });
  assert.equal(shown.length, 0);
});

test('shows title and body details for turn_complete when window is inactive', () => {
  const { notifier, shown } = makeNotifier();
  notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: {
      type: 'turn_complete',
      cancelled: false,
      turn_id: 't1',
      duration_ms: 192_000,
      input_tokens: 12_000,
      output_tokens: 3_000,
      cost_usd: 0.12,
      output: 'All tests pass.\nReady to review.',
    },
  });
  assert.equal(shown.length, 1);
  assert.equal(shown[0].notice.title, 'Session finished — Fix build');
  assert.equal(shown[0].notice.body, [
    'Duration: 3m 12s · completed',
    'Cost: $0.12 · tokens 12K in / 3K out',
    'All tests pass. Ready to review.',
  ].join('\n'));
});

test('dedupes repeated events for the same turn_id and scopes by workspace and session', () => {
  const { notifier, shown } = makeNotifier();
  const event = { type: 'turn_complete', cancelled: false, turn_id: 't1', duration_ms: 100 };
  notifier.onEngineEvent('D:\\ws-a', 'session/event', { sessionId: 's1', event });
  notifier.onEngineEvent('D:\\ws-a', 'session/event', { sessionId: 's1', event });
  notifier.onEngineEvent('D:\\ws-b', 'session/event', { sessionId: 's1', event });
  notifier.onEngineEvent('D:\\ws-a', 'session/event', { sessionId: 's2', event });
  assert.equal(shown.length, 3);
});

test('shows failure notice for error events and tracks duration from status_change', () => {
  let clock = 1_000;
  const { notifier, shown } = makeNotifier({ now: () => clock });
  notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'status_change', status: 'running' },
  });
  clock = 6_000;
  notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'error', turn_id: 'e1', message: 'provider timeout' },
  });
  assert.equal(shown.length, 1);
  assert.equal(shown[0].notice.title, 'Session failed — Fix build');
  assert.equal(shown[0].notice.body, 'Duration: 5s · failed — provider timeout');
});

test('ignores cancelled, non-terminal, non-session/event, and disabled notifications', () => {
  const cancelled = makeNotifier();
  cancelled.notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'turn_complete', cancelled: true, turn_id: 't1' },
  });
  assert.equal(cancelled.shown.length, 0);

  const nonTerminal = makeNotifier();
  nonTerminal.notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'text_chunk', chunk: 'working...' },
  });
  nonTerminal.notifier.onEngineEvent('D:\\ws', 'session/lifecycle', {
    sessionId: 's1',
    event: { type: 'turn_complete', cancelled: false, turn_id: 't1' },
  });
  assert.equal(nonTerminal.shown.length, 0);

  const disabled = makeNotifier({ isEnabled: () => false });
  disabled.notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'turn_complete', cancelled: false, turn_id: 't1' },
  });
  assert.equal(disabled.shown.length, 0);
});

test('clicking a notification opens the matching workspace and session', () => {
  const { notifier, shown, opened } = makeNotifier();
  notifier.onEngineEvent('D:\\repo-one', 'session/event', {
    sessionId: 'sess-42',
    event: { type: 'turn_complete', cancelled: false, turn_id: 't1', duration_ms: 500 },
  });
  assert.equal(shown.length, 1);
  shown[0].onClick();
  assert.deepEqual(opened, [{ workspace: 'D:\\repo-one', sessionId: 'sess-42' }]);
});

test('dedupes repeated terminal events without turn_id within a short window', () => {
  let clock = 10_000;
  const { notifier, shown } = makeNotifier({ now: () => clock });
  const event = { type: 'turn_complete', cancelled: false, duration_ms: 100 };
  notifier.onEngineEvent('D:\\ws', 'session/event', { sessionId: 's1', event });
  clock += 2_000;
  notifier.onEngineEvent('D:\\ws', 'session/event', { sessionId: 's1', event });
  assert.equal(shown.length, 1);

  clock += 4_000;
  notifier.onEngineEvent('D:\\ws', 'session/event', { sessionId: 's1', event });
  assert.equal(shown.length, 2);
});

test('falls back to short session id when sessionTitle returns null', () => {
  const { notifier, shown } = makeNotifier({ sessionTitle: () => null });
  notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 'abcdef1234567890',
    event: { type: 'turn_complete', cancelled: false, turn_id: 't1', duration_ms: 200 },
  });
  assert.equal(shown[0].notice.title, 'Session finished — session abcdef12');
});

test('formatSystemNotice formats success, failure, long-title truncation, and blank title fallback', () => {
  const ok = formatSystemNotice({
    title: 'Ship feature',
    failed: false,
    status: 'completed',
    durationMs: 2_000,
    output: 'Done.',
  });
  assert.deepEqual(ok, {
    title: 'Session finished — Ship feature',
    body: 'Duration: 2s · completed\nDone.',
  });

  const failed = formatSystemNotice({
    title: 'Deploy',
    failed: true,
    status: 'failed',
    error: 'network down',
  });
  assert.deepEqual(failed, {
    title: 'Session failed — Deploy',
    body: 'Status: failed — network down',
  });

  const longTitle = formatSystemNotice({
    title: 'a'.repeat(120),
    failed: false,
    status: 'completed',
  });
  assert.equal(longTitle.title, `Session finished — ${'a'.repeat(80)}...`);

  const blank = formatSystemNotice({
    title: '   \n\t  ',
    failed: false,
    status: 'completed',
  });
  assert.equal(blank.title, 'Session finished — session');
});

test('swallows notifier errors and records them via log', () => {
  const { notifier, logs } = makeNotifier({
    notify: () => {
      throw new Error('os notification blocked');
    },
  });
  assert.doesNotThrow(() => {
    notifier.onEngineEvent('D:\\ws', 'session/event', {
      sessionId: 's1',
      event: { type: 'turn_complete', cancelled: false, turn_id: 't1' },
    });
  });
  assert.ok(logs.some((line) => line.includes('os notification blocked')));
});

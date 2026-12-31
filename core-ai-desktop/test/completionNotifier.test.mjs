// Session-completion notifications: terminal-event filtering, formatting and settings shapes.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import notifierModule from '../dist/test/completionNotifier.js';
import rendererModule from '../dist/test/notifications.js';
import ocgCliModule from '../dist/test/ocgCli.js';

const {
  CompletionNotifier,
  formatCompletionNotice,
  formatDuration,
  isNotifySessionEnabled,
  normalizeNotifySessions,
  normalizeNotifyTarget,
  notifyHandshakeText,
  notifySessionKey,
  withNotifySession,
} = notifierModule;

const {
  defaultNotifyTarget,
  maskNotifyTarget,
  normalizeNotifySessionsMap,
  normalizeNotifyTargetView,
  notifyChannelLabel,
  notifyHasMultipleChannels,
  notifyNeedsWarmup,
  notifyTargetChannels,
  notifyTargetDisplayLabel,
  notifyTargetFromOcg,
  notifyTargetKey,
  notifyTargetOptionLabel,
  notifyTargetsForChannel,
  notifyVerifyFailureHint,
} = rendererModule;

const { normalizeOcgTargets } = ocgCliModule;

function tick() {
  return new Promise((resolve) => setImmediate(resolve));
}

function makeNotifier(overrides = {}) {
  const sent = [];
  const deliveries = [];
  const logs = [];
  const options = {
    isEnabled: () => true,
    target: () => ({ channel: 'openclaw-weixin', accountId: 'acct', target: 'peer@im.wechat', label: '微信 · Stephen' }),
    send: async (target, text) => {
      sent.push({ target, text });
      return { ok: true };
    },
    sessionTitle: () => 'Fix build',
    log: (line) => logs.push(line),
    onDelivery: (result) => deliveries.push(result),
    ...overrides,
  };
  return { notifier: new CompletionNotifier(options), sent, deliveries, logs };
}

test('formatCompletionNotice renders completed turns with duration, usage and output', () => {
  const text = formatCompletionNotice({
    title: 'Refactor auth',
    failed: false,
    status: 'completed',
    durationMs: 192_000,
    inputTokens: 12_000,
    outputTokens: 3_000,
    costUsd: 0.12,
    output: 'All tests pass.\nNext step: review.',
  });
  assert.equal(text, [
    'Session finished — Refactor auth',
    'Duration: 3m 12s · completed',
    'Cost: $0.12 · tokens 12K in / 3K out',
    'All tests pass. Next step: review.',
  ].join('\n'));
});

test('formatCompletionNotice carries max-turns and budget statuses', () => {
  const text = formatCompletionNotice({
    title: 'Long task',
    failed: false,
    status: 'stopped at max turns · budget exhausted',
    durationMs: 65_000,
  });
  assert.match(text, /Duration: 1m 05s · stopped at max turns · budget exhausted/);
  assert.doesNotMatch(text, /tokens/);
});

test('formatCompletionNotice renders failures without output or usage', () => {
  const text = formatCompletionNotice({
    title: 'Broken run',
    failed: true,
    status: 'failed',
    durationMs: 5_400,
    output: 'partial output',
    error: 'provider timeout',
    inputTokens: 10,
  });
  assert.equal(text, [
    'Session failed — Broken run',
    'Duration: 5s · failed — provider timeout',
  ].join('\n'));
});

test('formatCompletionNotice truncates details and normalizes whitespace', () => {
  const text = formatCompletionNotice({
    title: 'Title',
    failed: false,
    status: 'completed',
    output: `${'x'.repeat(250)}\nnext`,
  });
  const detail = text.split('\n').at(-1);
  assert.equal(detail.length, 203);
  assert.ok(detail.endsWith('...'));
});

test('formatDuration handles milliseconds, seconds, minutes and hours', () => {
  assert.equal(formatDuration(250), '250ms');
  assert.equal(formatDuration(1_500), '2s');
  assert.equal(formatDuration(65_000), '1m 05s');
  assert.equal(formatDuration(3_900_000), '1h 05m');
});

test('settings shapes keep only valid targets and enabled sessions', () => {
  assert.deepEqual(
    normalizeNotifyTarget({ channel: ' openclaw-weixin ', target: ' peer ', accountId: 'acct', label: '微信', chatType: 'direct' }),
    { channel: 'openclaw-weixin', target: 'peer', accountId: 'acct', label: '微信', chatType: 'direct' },
  );
  assert.equal(normalizeNotifyTarget({ channel: '', target: 'peer' }), null);
  assert.equal(normalizeNotifyTarget({ channel: 'x', target: '' }), null);
  assert.equal(normalizeNotifyTarget(null), null);
  assert.deepEqual(normalizeNotifySessions({ a: true, b: false, c: 'true' }), { a: true });
  assert.deepEqual(normalizeNotifySessions(null), {});
  assert.equal(notifySessionKey('D:\\ws', 's1'), 'D:\\ws::s1');
});

test('notifier sends one message for a completed turn and dedupes the same turn id', async () => {
  const { notifier, sent, deliveries } = makeNotifier();
  const event = { type: 'turn_complete', cancelled: false, turn_id: 't1', duration_ms: 1_200, output: 'done' };
  notifier.onEngineEvent('D:\\ws', 'session/event', { sessionId: 's1', event });
  notifier.onEngineEvent('D:\\ws', 'session/event', { sessionId: 's1', event });
  await tick();
  assert.equal(sent.length, 1);
  assert.equal(deliveries.length, 1);
  assert.equal(deliveries[0].ok, true);
  assert.match(sent[0].text, /^Session finished — Fix build/);
  assert.match(sent[0].text, /Duration: 1s · completed/);
});

test('notifier ignores cancelled, disabled, untargeted and non-terminal events', async () => {
  const cancelled = makeNotifier();
  cancelled.notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'turn_complete', cancelled: true, turn_id: 't1' },
  });
  await tick();
  assert.equal(cancelled.sent.length, 0);

  const disabled = makeNotifier({ isEnabled: () => false });
  disabled.notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'turn_complete', cancelled: false, turn_id: 't1' },
  });
  await tick();
  assert.equal(disabled.sent.length, 0);

  const untargeted = makeNotifier({ target: () => null });
  untargeted.notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'turn_complete', cancelled: false, turn_id: 't1' },
  });
  await tick();
  assert.equal(untargeted.sent.length, 0);
  assert.ok(untargeted.logs.some((line) => line.includes('target is not configured')));

  const nonTerminal = makeNotifier();
  nonTerminal.notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'text_chunk', chunk: 'hi' },
  });
  await tick();
  assert.equal(nonTerminal.sent.length, 0);
});

test('notifier sends a failed notice for error events and keeps the turn start for duration', async () => {
  const { notifier, sent } = makeNotifier();
  notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'status_change', status: 'running' },
  });
  notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'error', turn_id: 'e1', message: 'provider timeout' },
  });
  await tick();
  assert.equal(sent.length, 1);
  assert.match(sent[0].text, /^Session failed — Fix build/);
  assert.match(sent[0].text, /failed — provider timeout/);
});

test('notifier reports send failures and does not throw', async () => {
  const { notifier, deliveries } = makeNotifier({ send: async () => ({ ok: false, error: 'offline' }) });
  notifier.onEngineEvent('D:\\ws', 'session/event', {
    sessionId: 's1',
    event: { type: 'turn_complete', cancelled: false, turn_id: 't1' },
  });
  await tick();
  assert.equal(deliveries.length, 1);
  assert.equal(deliveries[0].ok, false);
  assert.equal(deliveries[0].error, 'offline');
});

test('notifier scopes dedupe keys by workspace and session', async () => {
  const { notifier, sent } = makeNotifier();
  const event = { type: 'turn_complete', cancelled: false, turn_id: 'same', duration_ms: 10 };
  notifier.onEngineEvent('D:\\ws-a', 'session/event', { sessionId: 's1', event });
  notifier.onEngineEvent('D:\\ws-b', 'session/event', { sessionId: 's1', event });
  notifier.onEngineEvent('D:\\ws-a', 'session/event', { sessionId: 's2', event });
  await tick();
  assert.equal(sent.length, 3);
});

test('renderer notification helpers label, mask and map targets', () => {
  assert.equal(notifyChannelLabel('openclaw-weixin'), '微信');
  assert.equal(notifyChannelLabel('qqbot'), 'QQ');
  assert.equal(notifyChannelLabel('custom'), 'custom');
  assert.equal(maskNotifyTarget('o9cq809xMvk5ISWQRsqSPSHR5Wxo@im.wechat'), 'o9cq…chat');
  assert.equal(maskNotifyTarget('short'), 'short');
  assert.equal(notifyTargetDisplayLabel(null), 'Not configured');
  assert.equal(
    notifyTargetDisplayLabel({ channel: 'openclaw-weixin', target: 'peer', label: 'Stephen' }),
    '微信 · Stephen',
  );
  assert.equal(
    notifyTargetDisplayLabel({ channel: 'openclaw-weixin', target: 'peer', label: 'Team', chatType: 'group' }),
    '微信 · Team (shared)',
  );
  const mapped = notifyTargetFromOcg({
    channel: 'openclaw-weixin',
    accountId: 'acct',
    target: 'peer@im.wechat',
    chatType: 'direct',
    senderName: 'Stephen',
  });
  assert.deepEqual(mapped, {
    channel: 'openclaw-weixin',
    accountId: 'acct',
    target: 'peer@im.wechat',
    label: 'Stephen',
    chatType: 'direct',
  });
  assert.equal(
    notifyTargetOptionLabel({ channel: 'qqbot', target: '1905153209', chatType: 'group', groupSubject: 'Team' }),
    'QQ · Team (shared)',
  );
  assert.equal(notifyTargetKey(mapped), 'openclaw-weixin\u0000acct\u0000peer@im.wechat');
  assert.deepEqual(normalizeNotifySessionsMap({ a: true, b: false }), { a: true });
  assert.equal(normalizeNotifyTargetView({ channel: 'qqbot', target: 'peer' }).channel, 'qqbot');
  assert.equal(normalizeNotifyTargetView({ channel: 'qqbot' }), null);
});

test('notification channel choices follow recency and never default to a group', () => {
  const targets = [
    { channel: 'qqbot', target: 'group-1', chatType: 'group', groupSubject: 'Team', lastSeenAt: 500 },
    { channel: 'openclaw-weixin', target: 'peer-a', chatType: 'direct', senderName: 'Stephen', lastSeenAt: 100 },
    { channel: 'telegram', target: 'peer-t', chatType: 'direct', senderName: 'Telegram Friend', lastSeenAt: 300 },
    { channel: 'openclaw-weixin', target: 'peer-b', chatType: 'direct', senderName: 'Second', lastSeenAt: 200 },
  ];
  assert.deepEqual(notifyTargetChannels(targets), ['qqbot', 'telegram', 'openclaw-weixin']);
  assert.equal(notifyHasMultipleChannels(targets), true);
  assert.equal(notifyHasMultipleChannels([targets[1]]), false);
  assert.equal(notifyHasMultipleChannels([]), false);
  assert.equal(notifyTargetKey(defaultNotifyTarget(targets)), 'telegram\u0000\u0000peer-t');
  assert.deepEqual(
    notifyTargetsForChannel(targets, 'openclaw-weixin').map((target) => target.target),
    ['peer-b', 'peer-a'],
  );
  assert.equal(notifyTargetKey(defaultNotifyTarget([targets[0]])), 'qqbot\u0000\u0000group-1');
  assert.equal(defaultNotifyTarget([]), null);
});

test('normalizeOcgTargets keeps usable rows and drops malformed ones', () => {
  const targets = normalizeOcgTargets([
    { channel: 'openclaw-weixin', accountId: 'acct', target: 'peer', chatType: 'direct', senderName: 'Stephen', lastSeenAt: 1, count: 2 },
    { channel: 'qqbot', target: 'group-1', chatType: 'group', groupSubject: 'Team' },
    { channel: '', target: 'skip' },
    { channel: 'skip', target: '' },
    null,
  ]);
  assert.deepEqual(targets, [
    { channel: 'openclaw-weixin', accountId: 'acct', target: 'peer', chatType: 'direct', senderName: 'Stephen', lastSeenAt: 1, count: 2 },
    { channel: 'qqbot', target: 'group-1', chatType: 'group', groupSubject: 'Team' },
  ]);
});

test('opting in verifies warm-up channels and explains how to warm them', () => {
  assert.match(notifyHandshakeText(), /任务完成后/);
  assert.match(notifyHandshakeText('Investigate the flaky build'), /会话「Investigate the flaky build」/);
  assert.match(notifyHandshakeText('  spaced \n title  '), /会话「spaced title」/);
  const long = notifyHandshakeText('x'.repeat(200));
  assert.match(long, /会话「x{60}\.\.\.」/);
  assert.equal(notifyNeedsWarmup('openclaw-weixin'), true);
  assert.equal(notifyNeedsWarmup('qqbot'), true);
  assert.equal(notifyNeedsWarmup('telegram'), false);
  assert.equal(notifyNeedsWarmup(''), false);
  assert.match(notifyVerifyFailureHint('openclaw-weixin'), /message the bot first/);
  assert.match(notifyVerifyFailureHint('qqbot'), /message the bot first/);
  assert.match(notifyVerifyFailureHint('telegram'), /Settings/);
  assert.doesNotMatch(notifyVerifyFailureHint('telegram'), /message the bot first/);
});

test('approval timeout cancelled turn sends a Session stopped notice instead of being swallowed', async () => {
  const { notifier, sent } = makeNotifier();
  notifier.onEngineEvent('/work', 'session/event', {
    sessionId: 's1',
    event: {
      type: 'turn_complete',
      turn_id: 't1',
      cancelled: true,
      cancel_reason: 'approval_timeout',
      cancel_detail: 'denied: edit_file, nobody answered the approval request within 5 minutes',
      duration_ms: 308_000,
    },
  });
  await tick();
  assert.equal(sent.length, 1);
  assert.match(sent[0].text, /^Session stopped — Fix build/);
  assert.match(sent[0].text, /approval timed out/);
  assert.doesNotMatch(sent[0].text, /Session finished|completed/);
});

test('approval denied and permission denied send Session stopped notices while plain cancel stays silent', async () => {
  const { notifier, sent } = makeNotifier();
  notifier.onEngineEvent('/work', 'session/event', {
    sessionId: 's1',
    event: {
      type: 'turn_complete',
      turn_id: 't-denied',
      cancelled: true,
      cancel_reason: 'approval_denied',
      cancel_detail: 'denied: edit_file',
    },
  });
  notifier.onEngineEvent('/work', 'session/event', {
    sessionId: 's1',
    event: {
      type: 'turn_complete',
      turn_id: 't-rule',
      cancelled: true,
      cancel_reason: 'permission_denied',
      cancel_detail: 'denied: run_bash_command, a saved permission rule always denies it',
    },
  });
  notifier.onEngineEvent('/work', 'session/event', {
    sessionId: 's1',
    event: {
      type: 'turn_complete',
      turn_id: 't-user-stop',
      cancelled: true,
    },
  });
  await tick();
  assert.equal(sent.length, 2);
  assert.match(sent[0].text, /approval denied/);
  assert.match(sent[1].text, /blocked by permission rule/);
});

test('withNotifySession and isNotifySessionEnabled handle Windows path casing consistently', () => {
  let map = withNotifySession({}, 'C:\\Users\\Liya\\Work', 's1', true);
  assert.equal(isNotifySessionEnabled(map, 'c:/users/liya/work', 's1'), true);
  assert.equal(isNotifySessionEnabled(map, 'C:\\Users\\Liya\\Work', 's1'), true);

  // Turning off under a different casing removes the old key so nothing continues sending.
  map = withNotifySession(map, 'c:/users/liya/work', 's1', false);
  assert.equal(isNotifySessionEnabled(map, 'C:\\Users\\Liya\\Work', 's1'), false);
  assert.equal(isNotifySessionEnabled(map, 'c:/users/liya/work', 's1'), false);
  assert.deepEqual(map, {});
});

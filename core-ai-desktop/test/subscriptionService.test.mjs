import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import originModule from '../dist/test/originStore.js';
import storeModule from '../dist/test/watchStore.js';
import serviceModule from '../dist/test/subscriptionService.js';

const { OriginStore } = originModule;
const { WatchStore } = storeModule;
const { SubscriptionService } = serviceModule;

function inbound() {
  return {
    id: 'm_1',
    channel: 'openclaw-weixin',
    accountId: 'acct',
    target: 'peer@im.wechat',
    sessionKey: 'session-key',
    chatType: 'direct',
    sender: { id: 'peer@im.wechat', name: '张三' },
    groupSubject: null,
    text: 'hi',
    media: [],
    platformMessageId: 'p_1',
    replyToId: null,
    wasMentioned: null,
    receivedAt: Date.now(),
    replyable: true,
  };
}

function harness(t, callEngine, options = {}) {
  const dir = mkdtempSync(path.join(tmpdir(), 'coreai-subscription-'));
  const store = WatchStore.open(path.join(dir, 'observations.db'));
  const origins = new OriginStore();
  const sent = [];
  const service = new SubscriptionService({
    store,
    origins,
    callEngine,
    send: async (target, text) => {
      sent.push({ target, text });
      return { ok: true };
    },
    sessionTitle: () => '报表任务',
    log: () => undefined,
    ...options,
  });
  service.start();
  t.after(() => {
    service.stop();
    store.close();
    rmSync(dir, { recursive: true, force: true });
  });
  return { store, origins, service, sent };
}

function origin(origins) {
  return origins.begin({ message: inbound(), workspace: 'ws-1', sessionId: 'channel-session' });
}

async function waitFor(predicate, timeoutMs = 2000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (predicate()) return;
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  throw new Error('timed out waiting for condition');
}

test('a watch binds one run and a matching ended event reaches the original channel', async (t) => {
  const calls = [];
  const { store, origins, service, sent } = harness(t, async (workspace, method, params) => {
    calls.push({ workspace, method, params });
    return { status: 'bound' };
  });
  origin(origins);

  const result = await service.handleHostRequest('ws-1', {
    operation: 'watch_session',
    sessionId: 'channel-session',
    payload: { sourceSessionId: 'source', sourceTaskRunId: 'run-1', runGeneration: 2, scope: 'current_task_run' },
  });
  assert.equal(result.status, 'active');
  assert.equal(calls[0].method, 'lifecycle/bind');
  assert.equal(calls[0].params.taskRunId, 'run-1');

  service.onEngineEvent('ws-1', 'session/lifecycle', {
    sessionId: 'source',
    event: { type: 'task_run.ended', event_id: 'e-1', task_run_id: 'run-1', run_generation: 2, outcome: 'returned', duration_ms: 900000 },
  });
  await waitFor(() => sent.length === 1);

  assert.equal(sent[0].target.channel, 'openclaw-weixin');
  assert.match(sent[0].text, /报表任务/);
  assert.match(sent[0].text, new RegExp(String(result.watchId)));
  assert.equal(store.getWatch(String(result.watchId)).deliveryState, 'accepted');

  const list = await service.handleHostRequest('ws-1', {
    operation: 'list_session_watches',
    sessionId: 'channel-session',
    payload: {},
  });
  assert.equal(list.watches.length, 1);
  assert.equal(list.watches[0].deliveryState, 'accepted');
});

test('an already-ended run is delivered immediately and reports its real outcome', async (t) => {
  const { service, origins, sent } = harness(t, async () => ({
    status: 'already_ended',
    lastEndedTaskRun: {
      run: { taskRunId: 'run-2', runGeneration: 3 },
      ended: { taskRunId: 'run-2', runGeneration: 3, outcome: 'failed', reason: 'boom', durationMs: 1000 },
    },
  }));
  origin(origins);

  const result = await service.handleHostRequest('ws-1', {
    operation: 'watch_session',
    sessionId: 'channel-session',
    payload: { sourceSessionId: 'source', sourceTaskRunId: 'run-2', runGeneration: 3, scope: 'explicit_task_run' },
  });
  assert.equal(result.status, 'already_ended');
  await waitFor(() => sent.length === 1);
  assert.match(sent[0].text, /已失败/);
  assert.doesNotMatch(sent[0].text, /boom/);
});

test('startup reconciliation turns an ended run into a delivery after a host restart', async (t) => {
  const { store, service, sent } = harness(t, async () => ({
    status: 'already_ended',
    lastEndedTaskRun: {
      run: { taskRunId: 'run-3', runGeneration: 4 },
      ended: { taskRunId: 'run-3', runGeneration: 4, outcome: 'returned', durationMs: 1000 },
    },
  }));
  store.createActiveWatch({
    watchId: 'watch-recovered',
    originId: 'origin-1',
    ownerSessionId: 'channel-session',
    sourceWorkspace: 'ws-1',
    sourceSessionId: 'source',
    taskRunId: 'run-3',
    runGeneration: 4,
    scope: 'current_task_run',
    action: 'notify_origin',
    sourceAlias: '报表任务',
    target: { channel: 'openclaw-weixin', accountId: 'acct', target: 'peer', chatType: 'direct' },
    expiresAt: Date.now() + 60_000,
  });

  service.start();
  await waitFor(() => sent.length === 1);
  assert.match(sent[0].text, /已正常收尾/);
  assert.equal(store.getWatch('watch-recovered').deliveryState, 'accepted');
});

test('the settings view lists and cancels watches without a channel origin', async (t) => {
  const { store, service } = harness(t, async () => ({ status: 'bound' }));
  store.createActiveWatch({
    watchId: 'watch-settings',
    originId: 'origin-1',
    ownerSessionId: 'channel-session',
    sourceWorkspace: 'ws-1',
    sourceSessionId: 'source',
    taskRunId: 'run-9',
    runGeneration: 1,
    scope: 'current_task_run',
    action: 'notify_origin',
    sourceAlias: '本地任务',
    target: { channel: 'openclaw-weixin', accountId: 'acct', target: 'peer-openid-123456', chatType: 'direct' },
    expiresAt: Date.now() + 60_000,
  });

  const listed = service.listForUi();
  assert.equal(listed.ok, true);
  assert.equal(listed.watches.length, 1);
  assert.equal(listed.watches[0].targetMasked.includes('peer'), true);

  const cancelled = service.cancelForUi('watch-settings');
  assert.equal(cancelled.ok, true);
  assert.equal(store.getWatch('watch-settings').state, 'cancelled');
});

test('a host request without an inbound origin is rejected', async (t) => {
  const { service } = harness(t, async () => ({ status: 'bound' }));
  await assert.rejects(
    () => service.handleHostRequest('ws-1', {
      operation: 'watch_session',
      sessionId: 'channel-session',
      payload: { sourceSessionId: 'source', sourceTaskRunId: 'run-1', runGeneration: 1 },
    }),
    (error) => error.code === 'NO_ORIGIN',
  );
});

test('late engine lifecycle events after stop and store close do not throw', (t) => {
  const { service, store } = harness(t, async () => ({ status: 'bound' }));
  service.start();
  service.stop();
  store.close();
  assert.doesNotThrow(() => {
    service.onEngineEvent('ws-1', 'session/lifecycle', {
      sessionId: 'source',
      event: { type: 'task_run.ended', task_run_id: 'run-1', run_generation: 1, outcome: 'cancelled' },
    });
  });
});

test('a watch follows its run through a restart and reports how the work really ended', async (t) => {
  const binds = [];
  let pending = true;
  const { store, service, sent } = harness(t, async (_workspace, method, params) => {
    binds.push([method, params.taskRunId, params.runGeneration]);
    return { status: 'bound' };
  }, { mayContinue: (_workspace, _sessionId, taskRunId) => pending && taskRunId === 'run-cut' });
  store.createActiveWatch({
    watchId: 'watch-1', originId: 'origin-1', ownerSessionId: 'channel-session', sourceWorkspace: 'ws-1', sourceSessionId: 'source',
    taskRunId: 'run-cut', runGeneration: 3, scope: 'current_task_run', action: 'notify_origin', sourceAlias: '报表任务',
    target: { channel: 'openclaw-weixin', accountId: 'acct', target: 'peer', chatType: 'direct' }, expiresAt: Date.now() + 60_000,
  });
  const ended = (runId, generation, outcome) => service.onEngineEvent('ws-1', 'session/lifecycle', {
    sessionId: 'source', event: { type: 'task_run.ended', task_run_id: runId, run_generation: generation, outcome, event_id: `e-${runId}` },
  });

  ended('run-cut', 3, 'interrupted');
  service.runsSettled();
  await new Promise((resolve) => setTimeout(resolve, 30));
  assert.deepEqual([sent.length, binds], [0, []], 'nobody is told while the run may still go on');

  await service.followContinuation({ workspace: 'ws-1', sessionId: 'source', interruptedRunId: 'run-cut', taskRunId: 'run-next', runGeneration: 1 });
  pending = false;
  assert.deepEqual(binds, [['lifecycle/bind', 'run-next', 1]]);
  ended('run-next', 1, 'returned');
  await waitFor(() => sent.length === 1);
  assert.match(sent[0].text, /已正常收尾/);
});

test('a registered worker result is relayed to the original channel when its turn completes', async (t) => {
  const { store, origins, service, sent } = harness(t, async () => ({ status: 'bound' }));
  origin(origins);
  const registered = await service.handleHostRequest('ws-1', {
    operation: 'deliver_result',
    sessionId: 'channel-session',
    payload: { workerSessionId: 'worker-1', turnId: 'turn-1', workerTitle: '[task] 跑测试' },
  });
  assert.equal(registered.status, 'registered');
  assert.equal(store.findResultDelivery('ws-1', 'worker-1', 'turn-1').state, 'registered');

  service.onSessionEvent('ws-1', {
    sessionId: 'worker-1',
    event: { type: 'turn_complete', turn_id: 'turn-1', output: '测试全部通过', cancelled: false },
  });
  await waitFor(() => sent.length === 1);
  assert.equal(sent[0].text, '测试全部通过', 'the worker output is delivered verbatim');
  assert.equal(sent[0].target.channel, 'openclaw-weixin');
  assert.equal(store.findResultDelivery('ws-1', 'worker-1', 'turn-1').state, 'matched');

  service.onSessionEvent('ws-1', { sessionId: 'worker-1', event: { type: 'turn_complete', turn_id: 'turn-1', output: 'again', cancelled: false } });
  service.onSessionEvent('ws-1', { sessionId: 'worker-2', event: { type: 'turn_complete', turn_id: 'turn-1', output: 'other', cancelled: false } });
  await new Promise((resolve) => setTimeout(resolve, 30));
  assert.equal(sent.length, 1);
});

test('a failed worker turn reports a short failure to the original channel', async (t) => {
  const { origins, service, sent } = harness(t, async () => ({ status: 'bound' }));
  origin(origins);
  await service.handleHostRequest('ws-1', {
    operation: 'deliver_result', sessionId: 'channel-session',
    payload: { workerSessionId: 'worker-1', turnId: 'turn-2', workerTitle: '跑测试' },
  });
  service.onSessionEvent('ws-1', { sessionId: 'worker-1', event: { type: 'error', turn_id: 'turn-2', message: 'model unavailable' } });
  await waitFor(() => sent.length === 1);
  assert.match(sent[0].text, /运行失败/);
  assert.match(sent[0].text, /model unavailable/);
});

test('deliver_result without an inbound origin is rejected', async (t) => {
  const { service } = harness(t, async () => ({ status: 'bound' }));
  await assert.rejects(() => service.handleHostRequest('ws-1', {
    operation: 'deliver_result', sessionId: 'channel-session',
    payload: { workerSessionId: 'worker-1', turnId: 'turn-1' },
  }), (error) => error.code === 'NO_ORIGIN');
});

test('startup reconciliation relays an already-ended worker turn once', async (t) => {
  const { store, service, sent } = harness(t, async (_workspace, method) => {
    if (method === 'lifecycle/inspect') {
      return { lastEndedTaskRun: { run: { taskRunId: 'run-7', runGeneration: 2 }, ended: { taskRunId: 'run-7', runGeneration: 2, outcome: 'returned' } } };
    }
    if (method === 'session/history') {
      return { messages: [{ role: 'assistant', text: '恢复后的结果' }] };
    }
    return {};
  });
  store.createResultDelivery({
    deliveryId: 'result-recovered', targetWorkspace: 'ws-1', workerSessionId: 'worker-7', workerTurnId: 'turn-7',
    workerTitle: '[task] 恢复', taskRunId: 'run-7', runGeneration: 2,
    target: { channel: 'openclaw-weixin', accountId: 'acct', target: 'peer', chatType: 'direct' },
  });
  service.start();
  await waitFor(() => sent.length === 1);
  assert.equal(sent[0].text, '恢复后的结果');
  assert.equal(store.getResultDelivery('result-recovered').state, 'matched');
});

// P0 IM bridge: one OCG message becomes one engine turn and one OCG reply. A message sent while a
// turn is running steers that turn, the way the chat composer does.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import bridgeModule from '../dist/test/channelBridge.js';

const { ChannelBridge } = bridgeModule;

function message(overrides = {}) {
  return {
    id: 'm_1',
    channel: 'openclaw-weixin',
    accountId: 'acct',
    target: 'peer@im.wechat',
    sessionKey: 'agent:main:openclaw-weixin:acct:direct:peer@im.wechat',
    chatType: 'direct',
    sender: { id: 'peer@im.wechat', name: '张三' },
    groupSubject: null,
    text: '你好',
    media: [],
    platformMessageId: 'p_1',
    replyToId: null,
    wasMentioned: null,
    receivedAt: Date.now(),
    replyable: true,
    ...overrides,
  };
}

function makeBridge(t, { messages, engine, progressDelayMs, approvalNoticeIntervalMs, store, sessionTitle, firstUserText, stageMedia, agent, history = [], onSend }) {
  const dir = mkdtempSync(path.join(tmpdir(), 'coreai-bridge-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const queue = [...messages];
  const replies = [];
  const acks = [];
  const sends = [];
  const repliesBeforeSend = [];
  const engineSends = [];
  const created = [];
  const renames = [];
  const ocg = {
    wait: async () => {
      if (queue.length > 0) return { ok: true, data: { messages: [queue.shift()] } };
      await new Promise((resolve) => setTimeout(resolve, 5));
      return { ok: true, data: { messages: [] } };
    },
    reply: async (id, text, isError) => {
      replies.push({ id, text, isError: isError === true });
      return { ok: true, data: {} };
    },
    ack: async (id) => {
      acks.push(id);
      return { ok: true, data: {} };
    },
    send: async (channel, to, text, accountId) => {
      const refused = await onSend?.(text);
      if (refused) return { ok: false, error: refused };
      sends.push({ channel, to, text, accountId });
      repliesBeforeSend.push(replies.length);
      return { ok: true, data: {} };
    },
  };
  const callEngine = async (workspace, method, params) => {
    if (method === 'session/create') {
      created.push(params);
      return { sessionId: `s_${created.length}` };
    }
    if (method === 'session/resume') return { sessionId: params.sessionId };
    if (method === 'session/send') {
      engineSends.push(params);
      const admission = typeof engine.admission === 'function' ? engine.admission(params) : engine.admission;
      if (engine.autoComplete !== false) {
        setTimeout(() => {
          bridge.onEngineEvent(workspace, 'session/event', {
            sessionId: params.sessionId,
            event: {
              type: 'turn_complete',
              output: engine.output ?? '回复内容',
              cancelled: false,
              ...(params.turnId ? { turn_id: params.turnId } : {}),
            },
          });
        }, engine.delayMs ?? 5);
      }
      return { accepted: admission !== 'rejected', queued: false, ...(admission ? { admission } : {}) };
    }
    if (method === 'session/history') return { messages: history };
    if (method === 'session/rename') {
      renames.push(params);
      return { sessionId: params.sessionId };
    }
    throw new Error(`unexpected engine method ${method}`);
  };
  if (store) writeFileSync(path.join(dir, 'bridge.json'), JSON.stringify(store), 'utf8');
  const states = [];
  const bridge = new ChannelBridge({
    workspace: () => 'D:/work',
    ...(agent ? { agent } : {}),
    callEngine,
    ocg,
    storeFile: path.join(dir, 'bridge.json'),
    consumer: 'core-ai-desktop',
    ...(sessionTitle ? { sessionTitle } : {}),
    ...(firstUserText ? { firstUserText } : {}),
    ...(stageMedia ? { stageMedia } : {}),
    ...(progressDelayMs === undefined ? {} : { progressDelayMs }),
    approvalNoticeDelayMs: 40,
    approvalNoticeIntervalMs: approvalNoticeIntervalMs ?? 0,
    onState: (state) => states.push(state),
    onSession: () => undefined,
    log: () => undefined,
  });
  // a failed assertion must not leave the inbox loop running, which would keep the test process alive
  t.after(() => bridge.stop());
  return { bridge, replies, acks, sends, repliesBeforeSend, engineSends, created, states, renames };
}

async function waitFor(predicate, timeoutMs = 2_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (predicate()) return;
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  throw new Error('condition was not met before timeout');
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function running(bridge) {
  bridge.onEngineEvent('D:/work', 'session/event', {
    sessionId: 's_1',
    event: { type: 'status_change', status: 'running' },
  });
}

function complete(bridge, turnId, output) {
  bridge.onEngineEvent('D:/work', 'session/event', {
    sessionId: 's_1',
    event: { type: 'turn_complete', output, cancelled: false, turn_id: turnId },
  });
}

test('direct message creates a session and replies with the turn output', async (t) => {
  const { bridge, replies, engineSends, created } = makeBridge(t, { messages: [message()], engine: { output: '你好，我是助手' } });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(created.length, 1);
  assert.equal(created[0].title, '微信 · 你好');
  assert.equal(created[0].agent, undefined, 'no agent option: session/create has no agent field');
  assert.equal(engineSends[0].turnId, 'm_1');
  assert.equal(engineSends[0].requestId, 'channel:m_1');
  assert.equal(engineSends[0].replyOnly, true, 'a phone chat gets no reply of a later turn');
  assert.deepEqual(replies[0], { id: 'm_1', text: '你好，我是助手', isError: false });
});

test('a new channel session is created with the configured agent role', async (t) => {
  const { bridge, replies, created } = makeBridge(t, {
    messages: [message()],
    engine: { output: '已派发' },
    agent: () => 'dispatcher',
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(created.length, 1);
  assert.equal(created[0].agent, 'dispatcher');
});

test('an existing mapped session is resumed without changing its role', async (t) => {
  const { bridge, replies, created } = makeBridge(t, {
    messages: [message()],
    engine: { output: '继续' },
    agent: () => 'dispatcher',
    store: {
      sessions: {
        'agent:main:openclaw-weixin:acct:direct:peer@im.wechat': {
          sessionId: 's_existing', workspace: 'D:/work', title: '旧会话', updatedAt: 1,
        },
      },
    },
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(created.length, 0, 'existing session is resumed, not created');
});

test('group message without a mention is acknowledged without running a turn', async (t) => {
  const { bridge, replies, acks, created } = makeBridge(t, {
    messages: [message({ chatType: 'group', groupSubject: '项目群', wasMentioned: false })],
    engine: {},
  });
  bridge.start();
  await waitFor(() => acks.length === 1);
  bridge.stop();
  assert.equal(replies.length, 0);
  assert.equal(created.length, 0);
});

test('a media-only message is staged and sent as an image part', async (t) => {
  const stageCalls = [];
  const { bridge, replies, engineSends, created } = makeBridge(t, {
    messages: [message({
      text: '',
      media: [{ path: 'C:/Users/me/.openclaw-channel-gateway/media/inbound/photo.jpg', url: null, mime: 'image/jpeg' }],
    })],
    engine: { output: '这张图里有一杯咖啡' },
    stageMedia: async (sessionId, sourcePaths) => {
      stageCalls.push({ sessionId, sourcePaths });
      return [{ path: `D:/home/.core-ai/app-server/staging/${sessionId}/photo.jpg`, name: 'photo.jpg', kind: 'image', size: 42 }];
    },
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(created.length, 1);
  assert.equal(created[0].title, '微信 · photo.jpg');
  assert.deepEqual(stageCalls, [{
    sessionId: 's_1',
    sourcePaths: ['C:/Users/me/.openclaw-channel-gateway/media/inbound/photo.jpg'],
  }]);
  assert.deepEqual(engineSends[0].parts, [
    { type: 'image', path: 'D:/home/.core-ai/app-server/staging/s_1/photo.jpg' },
  ]);
  assert.deepEqual(replies[0], { id: 'm_1', text: '这张图里有一杯咖啡', isError: false });
});

test('a text-plus-image message carries text and image parts', async (t) => {
  const { bridge, replies, engineSends, created } = makeBridge(t, {
    messages: [message({
      text: '看看这张图',
      media: [{ path: 'C:/inbound/photo.jpg', url: null, mime: 'image/jpeg' }],
    })],
    engine: {},
    stageMedia: async (sessionId) => [
      { path: `D:/staging/${sessionId}/photo.jpg`, name: 'photo.jpg', kind: 'image', size: 42 },
    ],
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(created[0].title, '微信 · 看看这张图');
  assert.deepEqual(engineSends[0].parts, [
    { type: 'text', text: '看看这张图' },
    { type: 'image', path: 'D:/staging/s_1/photo.jpg' },
  ]);
});

test('a media-only message whose attachments cannot be staged is answered with an error', async (t) => {
  const { bridge, replies, engineSends, created, acks } = makeBridge(t, {
    messages: [message({ text: '', media: [{ path: 'C:/inbound/broken.jpg', url: null, mime: 'image/jpeg' }] })],
    engine: {},
    stageMedia: async () => [],
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(created.length, 1);
  assert.equal(engineSends.length, 0);
  assert.deepEqual(replies[0], { id: 'm_1', text: '附件接收失败，请重试。', isError: true });
  assert.equal(acks.length, 0);
});

test('a staging failure is reported instead of sending an empty turn', async (t) => {
  const { bridge, replies, engineSends } = makeBridge(t, {
    messages: [message({ text: '', media: [{ path: 'C:/inbound/broken.jpg', url: null, mime: 'image/jpeg' }] })],
    engine: {},
    stageMedia: async () => { throw new Error('staging root is unwritable'); },
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(engineSends.length, 0);
  assert.deepEqual(replies[0], { id: 'm_1', text: '附件接收失败，请重试。', isError: true });
});

test('text survives a staging failure and is sent alone', async (t) => {
  const { bridge, replies, engineSends } = makeBridge(t, {
    messages: [message({ text: '图片没发出去也没关系', media: [{ path: 'C:/inbound/broken.jpg', url: null, mime: 'image/jpeg' }] })],
    engine: {},
    stageMedia: async () => [],
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.deepEqual(engineSends[0].parts, [{ type: 'text', text: '图片没发出去也没关系' }]);
  assert.equal(replies[0].isError, false);
});

test('an undownloaded media entry without text is acknowledged without a turn', async (t) => {
  const { bridge, replies, acks, created } = makeBridge(t, {
    messages: [message({ text: '', media: [{ path: null, url: 'https://cdn.example.com/a.jpg', mime: 'image/jpeg' }] })],
    engine: {},
  });
  bridge.start();
  await waitFor(() => acks.length === 1);
  bridge.stop();
  assert.equal(replies.length, 0);
  assert.equal(created.length, 0);
});

test('a redelivered message id is acknowledged without a second turn', async (t) => {
  const { bridge, replies, acks } = makeBridge(t, {
    messages: [message(), message({ id: 'm_1', text: '重复投递' })],
    engine: {},
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  await waitFor(() => acks.length === 1);
  bridge.stop();
  assert.equal(replies.length, 1);
});

test('a slow turn sends one processing hint before the reply', async (t) => {
  const { bridge, replies, sends } = makeBridge(t, {
    messages: [message()],
    engine: { output: '完成', delayMs: 80 },
    progressDelayMs: 10,
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(sends.length, 1);
  assert.equal(sends[0].text, '收到，正在处理…');
  assert.equal(sends[0].to, 'peer@im.wechat');
});

test('a fast turn sends no processing hint', async (t) => {
  const { bridge, replies, sends } = makeBridge(t, {
    messages: [message()],
    engine: { output: '快', delayMs: 5 },
    progressDelayMs: 50,
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  await new Promise((resolve) => setTimeout(resolve, 80));
  bridge.stop();
  assert.equal(sends.length, 0);
});

test('a legacy openid title is upgraded to the first user message', async (t) => {
  const sessionKey = message().sessionKey;
  const { bridge, replies, renames } = makeBridge(t, {
    messages: [message({ text: '第二个问题' })],
    engine: {},
    store: {
      sessions: {
        [sessionKey]: { sessionId: 's_legacy', workspace: 'D:/work', title: '微信 · 张三', updatedAt: Date.now() },
      },
      handled: {},
    },
    sessionTitle: () => '微信 · 张三',
    firstUserText: () => '第一个问题',
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.deepEqual(renames, [{ sessionId: 's_legacy', title: '微信 · 第一个问题' }]);
});

test('a message that arrives while a turn is running steers it instead of waiting behind it', async (t) => {
  const { bridge, replies, engineSends, sends } = makeBridge(t, {
    messages: [message(), message({ id: 'm_2', text: '再补一句' })],
    engine: {
      admission: (params) => (params.turnId === 'm_1' ? 'active' : 'steered'),
      autoComplete: false,
    },
  });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  await sleep(60);
  assert.equal(engineSends.length, 1, 'the second message waits until the first turn opens its input window');
  running(bridge);
  await waitFor(() => engineSends.length === 2);
  assert.equal(engineSends[1].turnId, 'm_2');
  await waitFor(() => replies.length === 1);
  assert.deepEqual(replies[0], { id: 'm_2', text: '收到，已并入当前任务。', isError: false });
  assert.equal(sends.length, 0);
  complete(bridge, 'm_1', '合并后的回答');
  await waitFor(() => replies.length === 2);
  assert.deepEqual(replies[1], { id: 'm_1', text: '合并后的回答', isError: false });
  bridge.stop();
});

test('a steered message still answers when the engine runs it as its own turn', async (t) => {
  const { bridge, replies, sends, engineSends } = makeBridge(t, {
    messages: [message(), message({ id: 'm_2', text: '再补一句' })],
    engine: {
      admission: (params) => (params.turnId === 'm_1' ? 'active' : 'steered'),
      autoComplete: false,
    },
  });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  running(bridge);
  await waitFor(() => replies.length === 1);
  assert.equal(replies[0].id, 'm_2');
  complete(bridge, 'm_2', '补充的回答');
  await waitFor(() => sends.length === 1);
  assert.deepEqual(sends[0], {
    channel: 'openclaw-weixin',
    to: 'peer@im.wechat',
    text: '补充的回答',
    accountId: 'acct',
  });
  complete(bridge, 'm_1', '原回答');
  await waitFor(() => replies.length === 2);
  bridge.stop();
});

test('a queued message gets a receipt and its answer when its turn runs', async (t) => {
  const { bridge, replies, sends } = makeBridge(t, {
    messages: [message()],
    engine: { admission: () => 'queued', autoComplete: false },
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  assert.deepEqual(replies[0], { id: 'm_1', text: '收到，正在排队处理。', isError: false });
  complete(bridge, 'm_1', '轮到我回答');
  await waitFor(() => sends.length === 1);
  assert.equal(sends[0].text, '轮到我回答');
  bridge.stop();
});

test('a message the engine refuses to queue is answered with a retry hint', async (t) => {
  const { bridge, replies } = makeBridge(t, {
    messages: [message()],
    engine: { admission: () => 'rejected' },
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(replies[0].isError, true);
  assert.match(replies[0].text, /排队已满/);
});

test('a user-renamed session title is never overwritten by the upgrade', async (t) => {
  const sessionKey = message().sessionKey;
  const { bridge, replies, renames } = makeBridge(t, {
    messages: [message()],
    engine: {},
    store: {
      sessions: {
        [sessionKey]: { sessionId: 's_legacy', workspace: 'D:/work', title: '微信 · 张三', updatedAt: Date.now() },
      },
      handled: {},
    },
    sessionTitle: () => '我的会话',
    firstUserText: () => '第一个问题',
  });
  bridge.start();
  await waitFor(() => replies.length === 1);
  bridge.stop();
  assert.equal(renames.length, 0);
});

const waitingIn = (...sessionIds) => sessionIds.map((sessionId) => ({ workspace: 'D:/work', sessionId }));
const approvalNotices = (sends) => sends.filter((sent) => sent.text.startsWith('正在等待桌面批准'));

test('the phone hears once that its task waits for an approval, before it gets the answer', async (t) => {
  const { bridge, replies, sends, engineSends } = makeBridge(t, { messages: [message()], engine: { autoComplete: false }, progressDelayMs: 5 });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await waitFor(() => approvalNotices(sends).length === 1);
  assert.deepEqual(sends.map((sent) => sent.text.slice(0, 8)), ['收到，正在处理…', '正在等待桌面批准']);
  assert.deepEqual([sends[1].channel, sends[1].to, sends[1].accountId], ['openclaw-weixin', 'peer@im.wechat', 'acct']);

  // a second subagent asks while the first request is still open: that is the same wait
  bridge.onApprovalsWaiting(waitingIn('s_1', 's_1'));
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await sleep(120);
  assert.equal(approvalNotices(sends).length, 1);

  bridge.onApprovalsWaiting([]);
  complete(bridge, 'm_1', '完成');
  await waitFor(() => replies.length === 1);
  assert.equal(replies[0].text, '完成');
  bridge.stop();
});

test('an approval answered right away does not disturb the phone', async (t) => {
  const { bridge, sends, engineSends } = makeBridge(t, { messages: [message()], engine: { autoComplete: false } });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await sleep(10);
  bridge.onApprovalsWaiting([]);
  await sleep(100);
  assert.deepEqual(approvalNotices(sends), []);
  bridge.stop();
});

test('approvals nobody on the phone waits for stay on the desktop', async (t) => {
  const { bridge, replies, sends, engineSends } = makeBridge(t, { messages: [message()], engine: { autoComplete: false } });
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  bridge.onApprovalsWaiting([{ workspace: 'D:/work', sessionId: 's_other' }, { workspace: 'D:/elsewhere', sessionId: 's_1' }]);
  await sleep(100);
  complete(bridge, 'm_1', '完成');
  await waitFor(() => replies.length === 1);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await sleep(100);
  assert.deepEqual(approvalNotices(sends), []);
  bridge.stop();
});

test('a message that finds its session already waiting for an approval is told so', async (t) => {
  const { bridge, sends } = makeBridge(t, { messages: [message()], engine: { admission: 'queued', autoComplete: false } });
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  bridge.start();
  await waitFor(() => approvalNotices(sends).length === 1);
  bridge.stop();
});

test('the next wait is announced again, but not more often than the interval allows', async (t) => {
  const { bridge, sends, engineSends } = makeBridge(t, { messages: [message()], engine: { autoComplete: false }, approvalNoticeIntervalMs: 250 });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await waitFor(() => approvalNotices(sends).length === 1);
  bridge.onApprovalsWaiting([]);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await sleep(120);
  assert.equal(approvalNotices(sends).length, 1, 'too early for another one');
  await waitFor(() => approvalNotices(sends).length === 2);
  bridge.stop();
});

test('switching the bridge off takes a pending notice with it', async (t) => {
  const { bridge, sends, engineSends } = makeBridge(t, { messages: [message()], engine: { autoComplete: false } });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  bridge.stop();
  await sleep(100);
  assert.deepEqual(approvalNotices(sends), []);
});

function turnStarted(bridge, ...messageIds) {
  bridge.onEngineEvent('D:/work', 'session/record', {
    sessionId: 's_1',
    record: { kind: 'turn_start', inputs: messageIds.map((id) => ({ client_turn_id: id })) },
  });
}

function cancelled(bridge, turnId) {
  bridge.onEngineEvent('D:/work', 'session/event', { sessionId: 's_1', event: { type: 'turn_complete', output: '', cancelled: true, turn_id: turnId } });
}

test('a notice on its way is delivered before the answer', async (t) => {
  const { bridge, replies, sends, repliesBeforeSend, engineSends } = makeBridge(t, {
    messages: [message()], engine: { autoComplete: false }, onSend: () => sleep(150),
  });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await sleep(90);
  const sending = sends.length === 0;
  bridge.onApprovalsWaiting([]);
  complete(bridge, 'm_1', '完成');
  await waitFor(() => replies.length === 1);
  assert.ok(sending, 'the turn ended while the notice was being sent');
  assert.equal(approvalNotices(sends).length, 1);
  assert.deepEqual(repliesBeforeSend, [0], 'no reply had been posted yet');
  bridge.stop();
});

test('a notice held up behind the processing hint is dropped once the approval is answered', async (t) => {
  let release;
  const hint = new Promise((resolve) => { release = resolve; });
  const { bridge, replies, sends, engineSends } = makeBridge(t, {
    messages: [message()], engine: { autoComplete: false }, progressDelayMs: 1, onSend: (text) => (text.startsWith('收到') ? hint : undefined),
  });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await sleep(120);
  bridge.onApprovalsWaiting([]);
  complete(bridge, 'm_1', '完成');
  release();
  await waitFor(() => replies.length === 1);
  assert.deepEqual(approvalNotices(sends), []);
  bridge.stop();
});

test('a notice the chat service did not take is sent again', async (t) => {
  let failures = 1;
  const { bridge, sends, engineSends } = makeBridge(t, {
    messages: [message()], engine: { autoComplete: false }, onSend: () => (failures-- > 0 ? 'offline' : undefined),
  });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await waitFor(() => approvalNotices(sends).length === 1);
  bridge.stop();
});

test('a steered message counts as waiting only once it runs as its own turn', async (t) => {
  const { bridge, sends, replies, engineSends } = makeBridge(t, {
    messages: [message(), message({ id: 'm_2', text: '换个做法' })],
    engine: { autoComplete: false, admission: (params) => (params.turnId === 'm_2' ? 'steered' : undefined) },
  });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  running(bridge);
  await waitFor(() => replies.length === 1);
  complete(bridge, 'm_1', '完成');
  await waitFor(() => replies.length === 2);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await sleep(120);
  assert.deepEqual(approvalNotices(sends), [], 'the turn it joined has answered');

  turnStarted(bridge, 'm_2');
  await waitFor(() => approvalNotices(sends).length === 1);
  bridge.onApprovalsWaiting([]);
  cancelled(bridge, 'm_2');
  await waitFor(() => sends.at(-1).text === '已取消。');
  bridge.stop();
});

test('messages that start a turn together leave nobody waiting once it is answered', async (t) => {
  const { bridge, sends, replies, engineSends } = makeBridge(t, {
    messages: [message(), message({ id: 'm_2', text: '还有这个' })],
    engine: { autoComplete: false, admission: (params) => (params.turnId === 'm_2' ? 'queued' : undefined) },
  });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  running(bridge);
  await waitFor(() => engineSends.length === 2 && replies.length === 1);
  turnStarted(bridge, 'm_1', 'm_2');
  complete(bridge, 'm_1', '完成');
  await waitFor(() => replies.length === 2);
  bridge.onApprovalsWaiting(waitingIn('s_1'));
  await sleep(120);
  assert.deepEqual(approvalNotices(sends), []);
  bridge.stop();
});

test('a cancelled turn is not answered with the reply to an earlier message', async (t) => {
  const { bridge, replies, engineSends } = makeBridge(t, {
    messages: [message()], engine: { autoComplete: false }, history: [{ role: 'user', text: '早先的问题' }, { role: 'assistant', text: '早先的回答' }],
  });
  bridge.start();
  await waitFor(() => engineSends.length === 1);
  cancelled(bridge, 'm_1');
  await waitFor(() => replies.length === 1);
  assert.equal(replies[0].text, '已取消。');
  bridge.stop();
});

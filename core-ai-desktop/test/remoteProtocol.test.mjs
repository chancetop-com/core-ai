// The remote semantic boundary: server SSE/history field names are normalized to the desktop's
// canonical local event/message shape before the renderer sees them.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import protocol from '../dist/test/remoteProtocol.js';

const { keepOwnAttachments, normalizeRemoteEvent, normalizeRemoteMessages } = protocol;

const upload = (type, category) => (name) => ({ descriptor: { type, category, url: `https://cdn/${name}`, fileName: name } });
const [picture, video, file] = [upload('IMAGE', 'multimodal'), upload('VIDEO', 'multimodal'), upload('FILE', 'sandbox')];
const user = (seq, content, attachments) => ({ role: 'user', content, seq, ...(attachments ? { attachments } : {}) });
const shown = (rows) => rows.map((row) => [row.content, (row.attachments ?? []).map((item) => item.descriptor.fileName)]);

test('attachments stay with the message that carried them, and their addresses go', () => {
  const rows = [user(1, 'look\n\nhttps://cdn/a.png\n[File uploaded to sandbox: /tmp/b.xlsx]'), user(3, 'https://cdn/c.png')];
  keepOwnAttachments(rows, [user(undefined, 'look', [picture('a.png'), file('b.xlsx')]), user(undefined, '', [picture('c.png')])]);
  assert.deepEqual(shown(rows), [['look', ['a.png', 'b.xlsx']], ['', ['c.png']]], 'a picture sent without words is one of them');

  const reloaded = [user(1, 'look\n\nhttps://cdn/a.png\n[File uploaded to sandbox: /tmp/b.xlsx]'), user(3, 'https://cdn/c.png')];
  keepOwnAttachments(reloaded, rows);
  assert.deepEqual(shown(reloaded), shown(rows), 'the next reload keeps them too');
});

test('an older message with the same words or the same file does not get them', () => {
  const known = [user(1, 'look\n\n[File uploaded to sandbox: /tmp/b.xlsx]'), user(3, 'look')];
  const rows = [...known.map((row) => ({ ...row })), user(5, 'look\n\n[File uploaded to sandbox: /tmp/b.xlsx]')];
  keepOwnAttachments(rows, [...known, user(undefined, 'look', [file('b.xlsx')])]);
  assert.deepEqual(shown(rows), [[known[0].content, []], ['look', []], ['look', ['b.xlsx']]]);
});

test('what the agent is told about a video goes with its address', () => {
  const hints = '[Video download] clip.mp4: https://cdn/clip.mp4 — use it with curl when the staged copy is missing\n\n[Video attachment: clip.mp4]\nreference: video_1';
  const rows = [user(1, `look\n\n${hints}`), user(3, hints)];
  keepOwnAttachments(rows, [user(undefined, 'look', [video('clip.mp4')]), user(undefined, '', [video('clip.mp4')])]);
  assert.deepEqual(shown(rows), [['look', ['clip.mp4']], ['', ['clip.mp4']]]);
});

test('messages the history does not have yet are named, ones it never got are not', () => {
  const [first, lost, second, onItsWay] = [user(undefined, 'first'), user(undefined, 'lost'), user(undefined, 'second'), user(undefined, 'third', [picture('c.png')])];
  assert.deepEqual(keepOwnAttachments([user(1, 'first'), user(3, 'second')], [first, lost, second, onItsWay]), [onItsWay]);
  assert.deepEqual(keepOwnAttachments([user(1, 'first')], [user(1, 'first')]), []);
});

test('messages from other clients keep their text as it is', () => {
  const rows = [user(1, 'look\n\nhttps://cdn/theirs.png')];
  keepOwnAttachments(rows, [user(undefined, 'look', [picture('mine.png')])]);
  assert.deepEqual(shown(rows), [['look\n\nhttps://cdn/theirs.png', []]]);
});

test('server text and reasoning chunks become canonical chunk events', () => {
  assert.equal(normalizeRemoteEvent({ type: 'text_chunk', content: 'hello' }).chunk, 'hello');
  assert.equal(normalizeRemoteEvent({ type: 'reasoning_chunk', content: 'think' }).chunk, 'think');
});

test('a final reasoning chunk closes the section and carries its duration', () => {
  const event = normalizeRemoteEvent({
    type: 'reasoning_chunk', content: '', is_final_chunk: true, reasoning: 'think', duration_ms: 1200,
  });
  assert.equal(event.final, true);
  assert.equal(event.reasoning, 'think');
  assert.equal(event.durationMs, 1200);
});

test('a first-token event carries the measured TTFT', () => {
  assert.equal(normalizeRemoteEvent({ type: 'llm_first_token', ttft_ms: 1840 }).ttftMs, 1840);
  assert.equal(normalizeRemoteEvent({ type: 'llm_first_token', ttftMs: 900 }).ttftMs, 900);
});

test('tool events normalize snake_case fields and argument objects', () => {
  const start = normalizeRemoteEvent({
    type: 'tool_start', call_id: 'c1', tool_name: 'web_search', tool_args: { query: 'x' }, tool_notes: 'diff', tool_type: 'mcp',
  });
  assert.equal(start.callId, 'c1');
  assert.equal(start.toolName, 'web_search');
  assert.equal(start.arguments, '{"query":"x"}');
  assert.equal(start.diff, 'diff');
  assert.equal(start.toolType, 'mcp');

  const result = normalizeRemoteEvent({
    type: 'tool_result', call_id: 'c1', tool_name: 'web_search', result: 'ok', status: 'success', tool_type: 'web', duration_ms: 40,
  });
  assert.equal(result.callId, 'c1');
  assert.equal(result.toolType, 'web');
  assert.equal(result.result, 'ok');
  assert.equal(result.durationMs, 40);
});

test('history roles and tool fields normalize before rendering', () => {
  const [user, agent] = normalizeRemoteMessages([
    { role: 'user', content: 'hi', seq: 1 },
    {
      role: 'agent', content: 'hello', thinking: 'why', seq: 2,
      thinking_blocks: [
        { text: 'why', duration_ms: 1200 },
        { text: 'again', duration_ms: 800 },
      ],
      tools: [{ call_id: 'c1', name: 'read', arguments: '{}', result: 'ok', status: 'success', tool_type: 'mcp', duration_ms: 30 }],
      events: [{ name: 'plan_update', data: '{"todos":[]}', card: '{"blocks":[]}' }],
    },
  ]);
  assert.equal(user.role, 'user');
  assert.equal(agent.role, 'assistant');
  assert.equal(agent.thinking, 'why');
  assert.equal(agent.thinkingBlocks.length, 2);
  assert.equal(agent.thinkingBlocks[1].text, 'again');
  assert.equal(agent.thinkingBlocks[0].durationMs, 1200);
  assert.equal(agent.tools[0].callId, 'c1');
  assert.equal(agent.tools[0].toolType, 'mcp');
  assert.equal(agent.events[0].callId, undefined);
});

test('subagent tool links survive the remote boundary', () => {
  const start = normalizeRemoteEvent({
    type: 'tool_start', call_id: 'c2', tool_name: 'grep', tool_args: {}, parent_call_id: 'c1',
  });
  assert.equal(start.parentCallId, 'c1');

  const [agent] = normalizeRemoteMessages([{
    role: 'agent', content: '', tools: [{ call_id: 'c2', name: 'grep', parent_call_id: 'c1' }],
  }]);
  assert.equal(agent.tools[0].parentCallId, 'c1');
});

test('unknown and malformed events are ignored', () => {
  assert.equal(normalizeRemoteEvent(null), null);
  assert.equal(normalizeRemoteEvent({ content: 'no type' }), null);
  assert.deepEqual(normalizeRemoteMessages(null), []);
});

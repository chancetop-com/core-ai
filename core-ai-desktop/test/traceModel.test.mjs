// Trajectory model: turns, inferred model steps, call outcomes and timing. Record shapes and their
// order follow the engine's TranscriptEventWriter (text, then reasoning, then the reply's calls).
// Run via `npm test` (builds dist/test/traceModel.js).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import trace from '../dist/test/traceModel.js';

const { buildTrace } = trace;

function log(turnId = 't1') {
  const records = [];
  const add = (ts, kind, fields = {}, turn = turnId) => {
    records.push({ v: 1, seq: records.length + 1, ts, kind, ...(turn ? { turn_id: turn } : {}), ...fields });
    return records;
  };
  return { records, add };
}
const user = (text) => ({ source: 'user', inputs: [{ text }] });
const steps = (turn) => turn.entries.filter((entry) => entry.type === 'step');
const callOf = (model, callId) => {
  const visit = (calls) => calls.flatMap((call) => [call, ...visit(call.children)]);
  return model.turns.flatMap((turn) => steps(turn)).flatMap((step) => visit(step.calls)).find((call) => call.callId === callId);
};

test('text and the reasoning written after it are one step, and the next reply after a result is another', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(3000, 'assistant_text', { text: 'reading' });
  add(3001, 'reasoning', { reasoning: 'need the file', durationMs: 900 });
  add(3010, 'tool_start', { callId: 'a', toolName: 'read_file', arguments: '{}' });
  add(3110, 'tool_result', { callId: 'a', toolName: 'read_file', status: 'success', result: 'x', durationMs: 90 });
  add(5000, 'assistant_text', { text: 'done' });
  add(5001, 'reasoning', { reasoning: 'finished' });
  add(5010, 'turn_complete', { duration_ms: 4010, input_tokens: 100, output_tokens: 10, cached_tokens: 60 });
  const [turn] = buildTrace(records, false).turns;
  const [first, second] = steps(turn);
  assert.equal(steps(turn).length, 2);
  assert.equal(first.text.length, 1);
  assert.equal(first.reasoning.length, 1);
  assert.deepEqual(first.span, { start: 1000, end: 3001 });
  assert.deepEqual(second.span, { start: 3110, end: 5001 });
  assert.equal(turn.status, 'done');
  assert.equal(turn.durationMs, 4010);
});

test('a reply that only called tools shows as model time without inventing a row', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'assistant_text', { text: 'first' });
  add(2001, 'tool_start', { callId: 'a', toolName: 'edit_file' });
  add(2050, 'tool_result', { callId: 'a', toolName: 'edit_file', status: 'success', durationMs: 40 });
  add(2055, 'tool_start', { callId: 'b', toolName: 'edit_file' });
  add(2100, 'tool_result', { callId: 'b', toolName: 'edit_file', status: 'success', durationMs: 40 });
  add(2900, 'tool_start', { callId: 'c', toolName: 'edit_file' });
  add(2950, 'tool_result', { callId: 'c', toolName: 'edit_file', status: 'success', durationMs: 40 });
  const model = buildTrace(records, true);
  const [step] = steps(model.turns[0]);
  assert.equal(steps(model.turns[0]).length, 1);
  assert.deepEqual(step.silentSpans, [{ start: 2100, end: 2900 }]);
  assert.equal(model.stats.replies, 2);
});

test('batch members are timed from the start of the batch, not from their shared result time', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'batch_tool_start', { tools: [{ call_id: 'a' }, { call_id: 'b' }] });
  add(2001, 'tool_start', { callId: 'a', toolName: 'read_file' });
  add(2005, 'tool_start', { callId: 'b', toolName: 'read_file' });
  add(4006, 'tool_result', { callId: 'a', toolName: 'read_file', status: 'success', durationMs: 100 });
  add(4007, 'tool_result', { callId: 'b', toolName: 'read_file', status: 'success', durationMs: 2000 });
  const model = buildTrace(records, true);
  assert.deepEqual(callOf(model, 'a').span, { start: 2005, end: 2105 });
  assert.deepEqual(callOf(model, 'b').span, { start: 2005, end: 4005 });
});

test('waiting for approval is not execution time', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'tool_start', { callId: 'a', toolName: 'run_bash_command' });
  add(2010, 'tool_approval', { callId: 'a', toolName: 'run_bash_command' });
  assert.equal(callOf(buildTrace(records, true), 'a').note, 'needs approval');
  add(62_010, 'tool_approval', { callId: 'a', decision: 'APPROVE' });
  add(62_520, 'tool_result', { callId: 'a', toolName: 'run_bash_command', status: 'success', result: 'ok', durationMs: 500 });
  const call = callOf(buildTrace(records, true), 'a');
  assert.deepEqual(call.wait, { start: 2010, end: 62_010 });
  assert.deepEqual(call.span, { start: 62_020, end: 62_520 });
  assert.equal(call.durationMs, 500);
});

test('outcomes come from the result text where the recorded status hides them', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  const cases = [
    ['exit', 'run_bash_command', 'success', 'Command exited with code 2:\nboom', 'failed', 'exit 2'],
    ['shellTimeout', 'run_bash_command', 'success', 'Command timed out after 30 seconds\n', 'failed', 'timed out'],
    ['quoted', 'read_file', 'success', 'Command exited with code 2:', 'success', null],
    ['timeout', 'web_fetch', 'failure', 'tool call timed out after 30000ms: web_fetch', 'failed', 'timed out'],
    ['steered', 'web_fetch', 'failure', 'Tool call cancelled: the user sent a new message', 'cancelled', 'cancelled'],
    ['skipped', 'web_fetch', 'failure', "Skipped: previous tool in group 'web' failed", 'cancelled', 'skipped'],
    ['plain', 'web_fetch', 'failure', 'ECONNRESET', 'failed', null],
    ['launched', 'task', 'async_launched', '<task-id>1</task-id>', 'background', 'background'],
    ['submitted', 'generate_video', 'pending', 'Video generation submitted.', 'background', 'background'],
    ['checked', 'get_video_status', 'pending', 'Video is still processing.', 'success', 'still running'],
    ['legacy', 'grep_file', 'unknown', 'x', 'unknown', null],
  ];
  cases.forEach(([callId, toolName, status, result], index) => {
    add(2000 + index * 10, 'tool_start', { callId, toolName });
    add(2005 + index * 10, 'tool_result', { callId, toolName, status, result, durationMs: 5 });
  });
  const model = buildTrace(records, true);
  for (const [callId, , , , status, note] of cases) {
    const call = callOf(model, callId);
    assert.deepEqual([callId, call.status, call.note], [callId, status, note]);
  }
  assert.equal(model.stats.failed, 4);
});

test('a failed command whose long output was shortened for the model still reads as failed', () => {
  const digest = (directory) => `[Tool result truncated]\nTool: run_bash_command\nFile: /tmp/out.txt\nTotal: 20000 tokens (exceeds 12000 token limit)\n\n${directory}=== HEAD (first 500 tokens) ===\nCommand exited with code 1:\n> Task :test FAILED`;
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  const cases = {
    stored: { result: digest('=== DIRECTORY (line ranges with ~2k-token spans) ===\nL1-87 (~2.0k tokens): Command exited with code 1:\nL88-170 (~2.0k tokens): ok\n\n') },
    // Over 32 KB only the opening survives inline, and the HEAD marker is beyond it.
    preview: { result_ref: '9.result.0', result_preview: digest('=== DIRECTORY (line ranges with ~2k-token spans) ===\nL1-87 (~2.0k tokens): Command exited with code 1:\n').split('=== HEAD')[0] },
    unstored: { result: digest('') },
    fine: { result: digest('').replace('Command exited with code 1:', 'BUILD SUCCESSFUL') },
  };
  for (const [callId, fields] of Object.entries(cases)) {
    add(2000, 'tool_start', { callId, toolName: 'run_bash_command' });
    add(2100, 'tool_result', { callId, toolName: 'run_bash_command', status: 'success', durationMs: 90, ...fields });
  }
  const model = buildTrace(records, true);
  assert.deepEqual(['stored', 'preview', 'unstored', 'fine'].map((id) => [callOf(model, id).status, callOf(model, id).note]),
    [['failed', 'exit 1'], ['failed', 'exit 1'], ['failed', 'exit 1'], ['success', null]]);
});

test('a pause while a sibling call waits for approval is not a model call', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'tool_start', { callId: 'read', toolName: 'read_file' });
  add(2050, 'tool_result', { callId: 'read', toolName: 'read_file', status: 'success', durationMs: 40 });
  add(2060, 'tool_start', { callId: 'one', toolName: 'generate_image' });
  add(2061, 'tool_approval', { callId: 'one', toolName: 'generate_image' });
  add(62_061, 'tool_approval', { callId: 'one', decision: 'APPROVE' });
  add(62_063, 'tool_start', { callId: 'two', toolName: 'generate_image' });
  const model = buildTrace(records, true);
  assert.deepEqual(steps(model.turns[0])[0].silentSpans, []);
  assert.equal(model.stats.replies, 1);
});

test('a background call still going when its turn ended is not reported as cancelled', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'tool_start', { callId: 'p', toolName: 'task' });
  add(2010, 'tool_result', { callId: 'p', toolName: 'task', status: 'async_launched', taskId: 'bg', durationMs: 5 });
  add(2500, 'tool_start', { callId: 'c', toolName: 'run_bash_command', parentCallId: 'p' });
  add(3000, 'turn_complete', { duration_ms: 2000 });
  const call = callOf(buildTrace(records, false), 'c');
  assert.deepEqual([call.status, call.note], ['unknown', 'result not recorded']);
});

test('tools a script called through the skill SDK are nested under its command', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'tool_start', { callId: 'sh', toolName: 'run_bash_command' });
  add(2500, 'custom', { name: 'skill_sdk_call', data: JSON.stringify({ call_id: 'x1', capability: 'web_search', status: 'failed', duration_ms: 400 }) });
  add(2600, 'custom', { name: 'artifact', data: '{}' });
  add(3000, 'tool_result', { callId: 'sh', toolName: 'run_bash_command', status: 'success', result: 'ok', durationMs: 990 });
  const model = buildTrace(records, true);
  const nested = callOf(model, 'sh').children;
  assert.deepEqual(nested.map((call) => [call.name, call.status, call.span]), [['web_search', 'failed', { start: 2100, end: 2500 }]]);
  assert.equal(model.stats.calls, 2);
});

test('a call without a result is running, denied or cut off depending on its turn', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'tool_start', { callId: 'a', toolName: 'run_bash_command' });
  assert.equal(callOf(buildTrace(records, true), 'a').status, 'running');
  assert.equal(callOf(buildTrace(records, true), 'a').span.end, null);
  const interrupted = buildTrace(records, false);
  assert.equal(interrupted.turns[0].status, 'cancelled');
  assert.equal(callOf(interrupted, 'a').status, 'cancelled');
  // The decision can be written after the turn it ended, without a turn id.
  add(3000, 'turn_complete', { cancelled: true, duration_ms: 2000 });
  add(3001, 'tool_approval', { callId: 'a', decision: 'DENY' }, null);
  assert.equal(callOf(buildTrace(records, false), 'a').status, 'denied');
});

test('a refused call stays denied when the engine closes it with a failure', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'tool_start', { callId: 'a', toolName: 'run_bash_command' });
  add(2001, 'tool_approval', { callId: 'a', decision: 'DENY' });
  add(2002, 'tool_result', { callId: 'a', toolName: 'run_bash_command', status: 'failure', result: 'denied: run_bash_command' });
  assert.equal(callOf(buildTrace(records, true), 'a').status, 'denied');
});

test('a call cut off by closing the app is not counted as a failure', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'tool_start', { callId: 'a', toolName: 'run_bash_command' });
  add(2001, 'tool_result', { callId: 'a', toolName: 'run_bash_command', status: 'failure',
    result: 'The session was closed while this call was running, so its outcome is unknown: it may have run fully, partly or not at all.' });
  const call = callOf(buildTrace(records, false), 'a');
  assert.deepEqual([call.status, call.note], ['cancelled', 'outcome unknown']);
});

test('subagent calls nest under the call that spawned them and never end the main reply', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'assistant_text', { text: 'delegating' });
  add(2010, 'tool_start', { callId: 'p', toolName: 'task' });
  add(2500, 'tool_start', { callId: 'c', toolName: 'read_file', parentCallId: 'p' });
  add(2600, 'tool_result', { callId: 'c', toolName: 'read_file', parentCallId: 'p', status: 'success', durationMs: 100 });
  add(4000, 'tool_result', { callId: 'p', toolName: 'task', status: 'success', durationMs: 1990 });
  add(5000, 'assistant_text', { text: 'back' });
  const model = buildTrace(records, true);
  const [first, second] = steps(model.turns[0]);
  assert.deepEqual(first.calls.map((call) => call.callId), ['p']);
  assert.deepEqual(first.calls[0].children.map((call) => call.callId), ['c']);
  assert.equal(second.span.start, 4000);
});

test('a background subagent call in a later turn is kept there, marked, and does not split the reply', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'tool_start', { callId: 'p', toolName: 'task' });
  add(2010, 'tool_result', { callId: 'p', toolName: 'task', status: 'async_launched', taskId: 'bg', durationMs: 5 });
  add(2020, 'turn_complete', { duration_ms: 1020 });
  add(9000, 'turn_start', user('next'), 't5');
  add(9500, 'assistant_text', { text: 'part one' }, 't5');
  add(9501, 'tool_start', { callId: 'late', toolName: 'read_file', parentCallId: 'p' }, 't5');
  add(9900, 'assistant_text', { text: 'part two' }, 't5');
  add(9950, 'task_status', { taskId: 'bg', status: 'completed' }, null);
  const model = buildTrace(records, true);
  assert.equal(callOf(model, 'late').orphan, true);
  assert.equal(steps(model.turns[1]).length, 1);
  assert.equal(steps(model.turns[1])[0].text.length, 2);
  assert.equal(callOf(model, 'p').taskStatus, 'completed');
});

test('the end of a video is shown on the call that submitted it, not on the checks made meanwhile', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('make a video'));
  add(2000, 'tool_start', { callId: 'submit', toolName: 'generate_video' });
  add(2010, 'tool_result', { callId: 'submit', toolName: 'generate_video', status: 'pending', taskId: 'v1', durationMs: 5 });
  add(3000, 'tool_start', { callId: 'check', toolName: 'get_video_status' });
  add(3010, 'tool_result', { callId: 'check', toolName: 'get_video_status', status: 'pending', taskId: 'v1', durationMs: 5 });
  add(4000, 'turn_complete', { duration_ms: 3000 });
  add(9000, 'task_status', { taskId: 'v1', toolName: 'generate_video', status: 'completed' }, null);
  const model = buildTrace(records, false);
  assert.equal(callOf(model, 'submit').taskStatus, 'completed');
  assert.equal(callOf(model, 'check').taskStatus, null);
  assert.equal(callOf(model, 'check').note, 'still running');
});

test('a steer is a user row where it was sent, and one that was withdrawn leaves nothing behind', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'assistant_text', { text: 'a' });
  add(2100, 'steer', { state: 'pending', text: 'also this' });
  add(2200, 'steer', { state: 'committed', ref_seq: 3 });
  add(3000, 'assistant_text', { text: 'b' });
  add(3100, 'steer', { state: 'pending', text: 'never mind' });
  add(3200, 'steer', { state: 'cancelled', ref_seq: 6 }, null);
  const [turn] = buildTrace(records, true).turns;
  assert.deepEqual(turn.entries.map((entry) => entry.type === 'note' ? entry.text : 'step'), ['step', 'also this', 'step']);
});

test('compression is one context row with its own duration, and an abandoned one leaves no row', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(1500, 'compression', { completed: false, before_count: 40, after_count: 30 });
  add(3500, 'compression', { completed: true, before_count: 40, after_count: 8, context_tokens: 91000, after_context_tokens: 23000 });
  add(4000, 'assistant_text', { text: 'on' });
  add(4100, 'compression', { completed: false, before_count: 9, after_count: 4 });
  add(4200, 'turn_complete', { duration_ms: 3200 });
  const [turn] = buildTrace(records, false).turns;
  const notes = turn.entries.filter((entry) => entry.type === 'note');
  assert.equal(notes.length, 1);
  assert.equal(notes[0].text, 'Context compressed: 40 → 8 messages · 91,000 → 23,000 tokens');
  assert.deepEqual(notes[0].span, { start: 1500, end: 3500 });
  assert.deepEqual(steps(turn)[0].span, { start: 3500, end: 4000 });
});

test('a turn closed by a later restart is not stretched to that moment', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'assistant_text', { text: 'partial' });
  add(900_000_000, 'turn_complete', { cancelled: true });
  const [turn] = buildTrace(records, false).turns;
  assert.deepEqual(turn.span, { start: 1000, end: 2000 });
  assert.equal(turn.durationMs, 1000);
  assert.equal(turn.status, 'cancelled');
});

test('records that arrive after a turn ended do not extend it', () => {
  const { records, add } = log();
  add(1000, 'turn_start', user('go'));
  add(2000, 'assistant_text', { text: 'x' });
  add(2001, 'turn_complete', { duration_ms: 1001 });
  add(60_000, 'custom', { name: 'memory', data: JSON.stringify({ phase: 'COMPLETED', added: ['notes.md'] }) }, null);
  const [turn] = buildTrace(records, false).turns;
  assert.deepEqual(turn.span, { start: 1000, end: 2001 });
  assert.equal(turn.entries.at(-1).text, 'Memory updated: notes.md');
});

test('a failed turn carries its error and usage; forked turns are left out of the totals', () => {
  const { records, add } = log();
  add(1000, 'turn_start', { ...user('old'), inherited: true });
  add(1500, 'turn_complete', { duration_ms: 500, input_tokens: 900, output_tokens: 9, inherited: true });
  add(2000, 'turn_start', user('new'), 't3');
  add(3000, 'error', { terminal: true, message: '429', input_tokens: 50, output_tokens: 5 }, 't3');
  const model = buildTrace(records, false);
  assert.equal(model.turns[1].status, 'failed');
  assert.equal(model.turns[1].durationMs, 1000);
  assert.equal(model.turns[1].entries[0].kind, 'error');
  assert.deepEqual(model.stats.usage, { input: 50, output: 5, cached: 0, cost: 0 });
});

test('history rebuilt from saved context has an order but no timing', () => {
  const turn = 'pabc';
  const model = buildTrace([
    { seq: -4, ts: 99, turn_id: turn, kind: 'turn_start', source: 'user', inputs: [{ text: 'old' }] },
    { seq: -3, ts: 99, turn_id: turn, kind: 'reasoning', reasoning: 'hm' },
    { seq: -2, ts: 99, turn_id: turn, kind: 'assistant_text', text: 'hi' },
    { seq: -1, ts: 99, turn_id: turn, kind: 'turn_complete' },
  ], false);
  assert.equal(model.turns[0].untimed, true);
  assert.equal(model.turns[0].span, null);
  assert.equal(steps(model.turns[0]).length, 1);
  assert.equal(steps(model.turns[0])[0].span, null);
});

test('a page that begins inside a turn still lists its steps and claims no duration', () => {
  const { records, add } = log('t0');
  add(5000, 'tool_result', { callId: 'x', toolName: 'read_file', status: 'success', durationMs: 10 });
  add(6000, 'assistant_text', { text: 'ok' });
  const [turn] = buildTrace(records, true).turns;
  assert.equal(turn.head.text, 'The start of this turn is not loaded yet');
  assert.equal(turn.durationMs, null);
  assert.equal(steps(turn).length, 2);
});

test('engine-written inputs are context, not something the user said', () => {
  const { records, add } = log();
  add(1000, 'turn_start', { source: 'task_note', inputs: [{ text: '<task-notification><task-id>1</task-id><status>completed</status><tool>shell</tool><result>ok</result></task-notification>' }] });
  add(2000, 'turn_start', user('[Scheduled task: nightly] run it'), 't2');
  add(3000, 'turn_start', user('hello'), 't3');
  const { turns } = buildTrace(records, false);
  assert.deepEqual(turns.map((turn) => [turn.head.kind, turn.head.label, turn.head.text]), [
    ['context', 'Background task', 'shell completed: ok'],
    ['context', 'Scheduled task', 'nightly: run it'],
    ['user', 'User', 'hello'],
  ]);
});

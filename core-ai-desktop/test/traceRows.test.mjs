// Trajectory rows, folding, search and timeline geometry. Run via `npm test`.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import trace from '../dist/test/traceModel.js';
import rowsModule from '../dist/test/traceRows.js';
import timeline from '../dist/test/traceTimeline.js';
import format from '../dist/test/traceFormat.js';

const { buildTrace } = trace;
const { buildRows, emptyFold, oneLine, revealRow, setLevelFolded, toggleFold, visibleRows } = rowsModule;
const { sequenceLayout, durationLayout, CELL_WIDTH } = timeline;

const records = [
  { seq: 1, ts: 1000, turn_id: 't1', kind: 'turn_start', source: 'user', inputs: [{ text: 'review it' }] },
  { seq: 2, ts: 2000, turn_id: 't1', kind: 'assistant_text', text: 'delegating' },
  { seq: 3, ts: 2000, turn_id: 't1', kind: 'tool_start', callId: 'p', toolName: 'task', arguments: '{"description":"Find files"}' },
  { seq: 4, ts: 2100, turn_id: 't1', kind: 'tool_start', callId: 'c', toolName: 'grep_file', arguments: '{"pattern":"a+b"}', parentCallId: 'p' },
  { seq: 5, ts: 2300, turn_id: 't1', kind: 'tool_result', callId: 'c', toolName: 'grep_file', status: 'success', result: 'src/one.ts:\n  needle', durationMs: 200, parentCallId: 'p' },
  { seq: 6, ts: 4000, turn_id: 't1', kind: 'tool_result', callId: 'p', toolName: 'task', status: 'success', result: 'two files', durationMs: 2000 },
  { seq: 7, ts: 5000, turn_id: 't1', kind: 'assistant_text', text: 'finished' },
  { seq: 8, ts: 5000, turn_id: 't1', kind: 'turn_complete', duration_ms: 4000 },
  { seq: 9, ts: 90_000_000, turn_id: 't9', kind: 'turn_start', source: 'user', inputs: [{ text: 'next day' }] },
  { seq: 10, ts: 90_001_000, turn_id: 't9', kind: 'assistant_text', text: 'hello' },
  { seq: 11, ts: 90_001_000, turn_id: 't9', kind: 'turn_complete', duration_ms: 1000 },
];
const build = (list = records, running = false) => buildRows(buildTrace(list, running));
const kinds = (rows) => rows.map((row) => row.kind);

test('rows follow the order of events, nested calls directly under their parent', () => {
  const rows = build();
  assert.deepEqual(kinds(rows), ['user', 'assistant', 'tool', 'subtool', 'assistant', 'user', 'assistant']);
  assert.equal(rows[2].summary, 'Find files');
  assert.equal(rows[3].output, 'src/one.ts: needle');
  assert.equal(new Set(rows.map((row) => row.id)).size, rows.length);
});

test('each switch folds its own level and a single row can differ from it', () => {
  const rows = build();
  const fold = emptyFold();
  setLevelFolded(fold, 'subcalls', true);
  assert.deepEqual(kinds(visibleRows(rows, fold, '')), ['user', 'assistant', 'tool', 'assistant', 'user', 'assistant']);
  setLevelFolded(fold, 'calls', true);
  assert.deepEqual(kinds(visibleRows(rows, fold, '')), ['user', 'assistant', 'assistant', 'user', 'assistant']);
  setLevelFolded(fold, 'turns', true);
  assert.deepEqual(kinds(visibleRows(rows, fold, '')), ['user', 'user']);
  toggleFold(fold, 'turns', rows[5].id);
  assert.deepEqual(kinds(visibleRows(rows, fold, '')), ['user', 'user', 'assistant']);
  revealRow(fold, rows[3]);
  assert.ok(visibleRows(rows, fold, '').includes(rows[3]));
});

test('search is literal, looks inside folded rows and at arguments and results', () => {
  const rows = build();
  const fold = emptyFold();
  setLevelFolded(fold, 'turns', true);
  assert.deepEqual(kinds(visibleRows(rows, fold, 'A+B')), ['subtool']);
  assert.deepEqual(kinds(visibleRows(rows, fold, 'needle')), ['subtool']);
  assert.deepEqual(visibleRows(rows, fold, 'a.b'), []);
});

test('a running turn ends with the reply being generated, unless a tool is executing', () => {
  const open = records.slice(0, 2);
  const generating = build(open, true).at(-1);
  assert.equal(generating.summary, 'Generating…');
  assert.deepEqual(generating.span, { start: 2000, end: null });
  assert.equal(build([...open, records[2]], true).at(-1).kind, 'tool');
  assert.equal(build(open, false).at(-1).summary, 'delegating');
});

test('only the main agent being idle means the model is working', () => {
  const start = { seq: 1, ts: 1000, turn_id: 't1', kind: 'turn_start', source: 'user', inputs: [{ text: 'go' }] };
  const make = { seq: 2, ts: 2000, turn_id: 't1', kind: 'tool_start', callId: 'make', toolName: 'run_bash_command' };
  const steer = { seq: 3, ts: 3000, turn_id: 't1', kind: 'steer', state: 'pending', text: 'hurry' };
  const generating = (list) => build(list, true).some((row) => row.summary === 'Generating…');
  assert.equal(generating([start, make, steer]), false, 'a message sent meanwhile does not end the command');
  assert.equal(generating([start, { ...make, parentCallId: 'elsewhere' }]), true, 'a background call does not hide the model');
  const began = { seq: 2, ts: 2000, turn_id: 't1', kind: 'compression', completed: false };
  const reply = { seq: 3, ts: 3000, turn_id: 't1', kind: 'assistant_text', text: 'carrying on' };
  assert.equal(build([start, began], true).at(-1).summary, 'Compressing the context…');
  assert.deepEqual(build([start, began, reply], true).map((row) => row.summary), ['go', 'carrying on', 'Generating…']);
});

test('sequence cells are equal and in order; every turn after the first starts with a break', () => {
  const rows = build();
  const layout = sequenceLayout(rows, 100);
  assert.deepEqual(layout.cells.map((cell) => cell.x), rows.map((_row, index) => index * CELL_WIDTH));
  assert.equal(layout.breaks.length, 1);
  assert.equal(sequenceLayout(rows, 900).width, 900);
});

test('duration bars are proportional and the night between two turns takes no room', () => {
  const model = buildTrace(records, false);
  const layout = durationLayout(model, buildRows(model), 1014, 0);
  assert.equal(layout.width, 1014);
  const widthOf = (seq) => layout.cells.find((cell) => cell.rowId === `c:${seq}`).width;
  assert.ok(Math.abs(widthOf(3) / widthOf(4) - 10) < 0.01);
  assert.ok(layout.cells.every((cell) => cell.x >= 0 && cell.x + cell.width <= layout.width + 2));
  const child = layout.cells.find((cell) => cell.rowId === 'c:4');
  const parent = layout.cells.find((cell) => cell.rowId === 'c:3');
  assert.ok(child.x >= parent.x && child.x + child.width <= parent.x + parent.width);
});

test('what is recorded after a turn ended stays at its end on the duration axis', () => {
  const list = [
    ...records.slice(0, 8),
    { seq: 8.5, ts: 400_000, kind: 'custom', name: 'memory', data: JSON.stringify({ phase: 'COMPLETED', updated: ['a.md'] }) },
    { seq: 8.6, ts: 500_000, kind: 'compression', completed: true, before_count: 9, after_count: 2 },
    ...records.slice(8),
  ];
  const model = buildTrace(list, false);
  const layout = durationLayout(model, buildRows(model), 1000, 0);
  const [separator] = layout.breaks;
  const late = layout.cells.filter((cell) => ['n:8.5:0', 'n:8.6:0'].includes(cell.rowId));
  assert.equal(late.length, 2);
  assert.ok(late.every((cell) => cell.x + cell.width <= separator), JSON.stringify(late));
});

test('a bar of model time without a message keeps its own length', () => {
  const list = [
    { seq: 1, ts: 0 + 1, turn_id: 't1', kind: 'turn_start', source: 'user', inputs: [{ text: 'go' }] },
    { seq: 2, ts: 2001, turn_id: 't1', kind: 'assistant_text', text: 'look' },
    { seq: 3, ts: 2001, turn_id: 't1', kind: 'tool_start', callId: 'a', toolName: 'read_file' },
    { seq: 4, ts: 2101, turn_id: 't1', kind: 'tool_result', callId: 'a', toolName: 'read_file', status: 'success', durationMs: 100 },
    { seq: 5, ts: 62_101, turn_id: 't1', kind: 'tool_start', callId: 'b', toolName: 'read_file' },
  ];
  const model = buildTrace(list, true);
  const spans = durationLayout(model, buildRows(model), 1000, 63_000).cells.filter((cell) => cell.rowId === 's:2').map((cell) => cell.span.end - cell.span.start);
  assert.deepEqual(spans, [2000, 60_000]);
});

test('single-line text and numbers stay short', () => {
  assert.equal(oneLine('  a\n\n  b\tc '), 'a b c');
  assert.equal(oneLine('x'.repeat(5000)).length, 321);
  assert.deepEqual([0, 420, 6100, 9960, 59_600, 151_000, 3_900_000].map(format.formatDuration), ['0ms', '420ms', '6.1s', '10s', '1m 0s', '2m 31s', '1h 5m']);
  assert.deepEqual([999, 1000, 9940, 184_200, 999_600, 3_400_000].map(format.compactCount), ['999', '1K', '9.9K', '184K', '1M', '3.4M']);
});

test('the status is not repeated when its note already opens with it', () => {
  assert.equal(format.statusText('success', null), 'success');
  assert.equal(format.statusText('failed', 'exit 2'), 'failed · exit 2');
  assert.equal(format.statusText('background', 'background'), 'background');
  assert.equal(format.statusText('background', 'background · completed'), 'background · completed');
});

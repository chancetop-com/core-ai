// Trajectory record store against a paging engine: tail sync, gaps, undo, races. Run via `npm test`.
import { afterEach, beforeEach, mock, test } from 'node:test';
import assert from 'node:assert/strict';
import storeModule from '../dist/test/traceStore.js';

const { TraceStore } = storeModule;

// Sync is debounced; a mocked clock keeps these tests independent of how busy the machine is.
beforeEach(() => mock.timers.enable({ apis: ['setTimeout'] }));
afterEach(() => mock.timers.reset());
const pass = async (ms) => {
  mock.timers.tick(ms);
  await new Promise((resolve) => setImmediate(resolve));
};
const settle = async () => {
  for (let round = 0; round < 4; round += 1) await pass(200);
};

/** Pages backwards from the end like TranscriptReader, one turn holding every record. */
function engine(count) {
  const state = { log: [], calls: [], fail: false, gate: null };
  const append = (kind = 'assistant_text') => { state.log.push({ v: 1, seq: state.log.length + 1, kind }); return state.log.length; };
  for (let index = 0; index < count; index += 1) append(index === 0 ? 'turn_start' : undefined);
  const page = async (params) => {
    state.calls.push(params);
    if (state.gate) await state.gate;
    if (state.fail) throw new Error('engine is gone');
    const eligible = state.log.filter((record) => record.seq < (params.beforeSeq ?? Infinity) && !record.hidden);
    const records = eligible.slice(-params.maxRecords);
    return { records, total_turns: 1, max_seq: state.log.length, next_before_seq: records.length < eligible.length ? records[0].seq : null, source: 'transcript' };
  };
  return { state, append, source: { page } };
}
const seqs = (store) => store.records.map((record) => record.seq);
const range = (from, to) => Array.from({ length: to - from + 1 }, (_value, index) => from + index);

test('opens with a page, then fetches only the tail a push announced', async () => {
  const { state, append, source } = engine(40);
  let changes = 0;
  const store = new TraceStore(source, () => { changes += 1; });
  store.setActive(true);
  await settle();
  assert.equal(store.phase, 'ready');
  assert.deepEqual(seqs(store), range(1, 40));
  store.announce(append(), 'tool_start');
  store.announce(append(), 'tool_result');
  await settle();
  assert.deepEqual(seqs(store), range(1, 42));
  assert.equal(state.calls.length, 2);
  assert.ok(state.calls[1].maxRecords <= 10);
  assert.ok(changes >= 2);
  store.dispose();
});

test('walks back until a long unseen tail meets what is loaded', async () => {
  const { append, source } = engine(10);
  const store = new TraceStore(source, () => undefined);
  store.setActive(true);
  await settle();
  // One push stands for many: records written while the engine's notifications were coalesced.
  for (let index = 0; index < 1500; index += 1) append();
  store.announce(1510, 'tool_result');
  await settle();
  assert.deepEqual(seqs(store), range(1, 1510));
  store.dispose();
});

test('a hidden trace stays quiet and catches up when it is shown again', async () => {
  const { state, append, source } = engine(5);
  const store = new TraceStore(source, () => undefined);
  store.setActive(true);
  await settle();
  store.setActive(false);
  store.announce(append(), 'tool_start');
  await settle();
  assert.equal(state.calls.length, 1);
  store.setActive(true);
  await settle();
  assert.deepEqual(seqs(store), range(1, 6));
  store.dispose();
});

test('an undo drops the turns the engine no longer lists', async () => {
  const { state, append, source } = engine(6);
  const store = new TraceStore(source, () => undefined);
  store.setActive(true);
  await settle();
  for (const record of state.log.slice(3)) record.hidden = true;
  const rewind = append('rewind');
  state.log.at(-1).hidden = true;
  store.announce(rewind, 'rewind');
  await settle();
  assert.deepEqual(seqs(store), [1, 2, 3]);
  store.dispose();
});

test('a record the engine never lists is not asked for again', async () => {
  const { state, append, source } = engine(3);
  const store = new TraceStore(source, () => undefined);
  store.setActive(true);
  await settle();
  const seq = append('session_start');
  state.log.at(-1).hidden = true;
  store.announce(seq, 'session_start');
  await settle();
  await settle();
  assert.equal(state.calls.length, 2);
  store.dispose();
});

test('a failed sync keeps the loaded steps and the next push recovers', async () => {
  const { state, append, source } = engine(4);
  const store = new TraceStore(source, () => undefined);
  store.setActive(true);
  await settle();
  state.fail = true;
  store.announce(append(), 'tool_start');
  await settle();
  assert.equal(store.phase, 'ready');
  assert.deepEqual(seqs(store), range(1, 4));
  state.fail = false;
  store.announce(append(), 'tool_result');
  await settle();
  assert.deepEqual(seqs(store), range(1, 6));
  store.dispose();
});

test('a first load that fails says so and can be retried', async () => {
  const { state, source } = engine(4);
  state.fail = true;
  const store = new TraceStore(source, () => undefined);
  store.setActive(true);
  await settle();
  assert.equal(store.phase, 'failed');
  assert.equal(store.error, 'engine is gone');
  state.fail = false;
  store.retry();
  await settle();
  assert.equal(store.phase, 'ready');
  assert.deepEqual(seqs(store), range(1, 4));
  store.dispose();
});

test('earlier pages are added in front, also when asked for during a sync', async () => {
  const { state, append, source } = engine(2500);
  const store = new TraceStore(source, () => undefined);
  store.setActive(true);
  await settle();
  assert.equal(store.earlierBefore, 1501);
  let open;
  state.gate = new Promise((resolve) => { open = resolve; });
  store.announce(append(), 'tool_start');
  await settle();
  const earlier = store.loadEarlier();
  assert.equal(store.loadingEarlier, true, 'the click is acknowledged at once');
  open();
  await earlier;
  assert.equal(store.loadingEarlier, false);
  assert.deepEqual(seqs(store), range(501, 2501));
  assert.equal(store.records.at(-1).seq, 2501);
  assert.equal(store.earlierBefore, 501);
  store.dispose();
});

test('a replaced engine is read back to where the reader had loaded', async () => {
  const { append, source } = engine(2500);
  const store = new TraceStore(source, () => undefined);
  store.setActive(true);
  await settle();
  await store.loadEarlier();
  const kept = store.records[0];
  append();
  store.invalidate();
  await settle();
  assert.equal(store.records.at(-1).seq, 2501);
  assert.ok(store.records[0].seq <= kept.seq);
  assert.equal(store.records.length, store.records.at(-1).seq - store.records[0].seq + 1);
  store.dispose();
});

test('one failed sync does not cost the earlier pages', async () => {
  const { state, append, source } = engine(2500);
  const store = new TraceStore(source, () => undefined);
  store.setActive(true);
  await settle();
  await store.loadEarlier();
  state.fail = true;
  store.announce(append(), 'tool_start');
  await settle();
  state.fail = false;
  store.announce(append(), 'tool_result');
  await settle();
  assert.deepEqual(seqs(store), range(501, 2502));
  store.dispose();
});

test('records written while a page is being cut are fetched, although max_seq already counts them', async () => {
  const { state, append, source } = engine(20);
  const racing = {
    page: async (params) => {
      const page = await source.page(params);
      if (state.calls.length > 1) return page;
      append();
      append('turn_complete');
      return { ...page, max_seq: state.log.length };
    },
  };
  const store = new TraceStore(racing, () => undefined);
  store.setActive(true);
  await pass(1);
  store.announce(21, 'assistant_text');
  store.announce(22, 'turn_complete');
  assert.equal(store.behind, true);
  await settle();
  assert.deepEqual(seqs(store), range(1, 22));
  assert.equal(store.behind, false);
  store.dispose();
});

test('a page that starts with a record outside any turn still has something before it', async () => {
  const { state, source } = engine(1500);
  // The engine leaves the pointer out when the first record of a cut page has no turn id.
  const store = new TraceStore({ page: async (params) => ({ ...await source.page(params), next_before_seq: null }) }, () => undefined);
  store.setActive(true);
  await settle();
  assert.equal(store.earlierBefore, 501);
  await store.loadEarlier();
  assert.deepEqual(seqs(store), range(1, 1500));
  assert.equal(store.earlierBefore, null);
  store.dispose();
});

test('a trace that failed to load is not asked for again by being laid out', async () => {
  const { state, source } = engine(3);
  state.fail = true;
  const store = new TraceStore(source, () => undefined);
  for (let index = 0; index < 5; index += 1) {
    store.setActive(true);
    await pass(1);
  }
  assert.equal(state.calls.length, 1);
  store.setActive(false);
  store.setActive(true);
  await settle();
  assert.equal(state.calls.length, 2);
  store.dispose();
});

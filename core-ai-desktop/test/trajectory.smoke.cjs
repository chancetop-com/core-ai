// Electron smoke for the Trajectory tab: mounts the real pane and styles.css over a chat-shaped page
// with a scripted record source, then checks layout, windowing, scroll keeping while live, focus and
// the narrow inspector with real input events.
// Run with: node_modules/.bin/electron test/trajectory.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { buildSync } = require('esbuild');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { pathToFileURL } = require('node:url');

const renderer = path.join(__dirname, '..', 'src', 'renderer');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-trajectory-'));

const entry = `
import { TracePane } from ${JSON.stringify(path.join(renderer, 'trace', 'tracePane.ts'))};
const log = [];
const add = (kind, fields) => log.push({ v: 1, seq: log.length + 1, ts: 1000 + log.length * 500, turn_id: 't1', kind, ...fields });
add('turn_start', { source: 'user', inputs: [{ text: 'Check every module' }] });
for (let step = 0; step < 100; step += 1) {
  add('assistant_text', { text: 'Batch ' + step });
  for (let call = 0; call < 4; call += 1) {
    const callId = step + '-' + call;
    add('tool_start', { callId, toolName: 'run_bash_command', arguments: JSON.stringify({ command: 'lint', description: 'Lint ' + callId }) });
    add('tool_result', { callId, toolName: 'run_bash_command', status: 'success', result: call === 3 ? 'Command exited with code 1:\\nbad' : 'clean', durationMs: 400 });
  }
}
const page = async ({ maxRecords, beforeSeq = Infinity }) => {
  const eligible = log.filter((record) => record.seq < beforeSeq);
  const records = eligible.slice(-maxRecords);
  return { records, max_seq: log.length, total_turns: 1, source: 'transcript', next_before_seq: records.length < eligible.length ? records[0].seq : null };
};
const pane = new TracePane({ page: (_session, params) => page(params), payload: async () => ({ text: 'full' }), openBlob: async () => {}, copy: async () => {}, showChat: () => {} });
const stack = document.getElementById('stack');
stack.append(pane.root);
stack.classList.add('trace-open');
pane.show('s1', true);
window.pane = pane;
window.write = (kind, fields) => { add(kind, fields); pane.onRecord('s1', log.length, kind); };
`;

writeFileSync(path.join(dir, 'entry.ts'), entry);
buildSync({ entryPoints: [path.join(dir, 'entry.ts')], outfile: path.join(dir, 'entry.js'), bundle: true, format: 'iife', target: 'chrome120' });
writeFileSync(path.join(dir, 'index.html'), `<!doctype html>
<html lang="en" data-mode="light" data-theme="warm-paper"><head><meta charset="utf-8">
<link rel="stylesheet" href="${pathToFileURL(path.join(renderer, 'styles.css')).href}">
<style>html, body { height: 100%; margin: 0; overflow: hidden; } .chat { height: 100%; }</style></head>
<body><div class="chat"><div class="chat-main">
<div class="chat-header"><span class="chat-title">Session</span></div>
<div class="session-stack" id="stack"><div class="session-view"><div class="transcript" id="transcript"><div style="height:3000px"></div></div></div></div>
<div class="composer"><div class="composer-card" style="height:90px"></div></div>
</div></div><script src="entry.js"></script></body></html>`);

const probe = `(() => {
  const list = document.querySelector('.trace-list');
  const rows = [...document.querySelectorAll('.trace-row')];
  const box = (selector) => { const r = document.querySelector(selector).getBoundingClientRect(); return { left: r.left, right: r.right, top: r.top, bottom: r.bottom, width: r.width, height: r.height }; };
  return {
    rows: rows.length, cells: document.querySelectorAll('.trace-cell').length,
    ordered: rows.every((row, index) => index === 0 || parseFloat(row.style.top) > parseFloat(rows[index - 1].style.top)),
    last: rows.at(-1)?.innerText.replace(/\\s+/g, ' ') ?? '',
    fromBottom: list.scrollHeight - list.scrollTop - list.clientHeight, scrollTop: list.scrollTop,
    pane: box('.trace-pane'), stack: box('#stack'), list: box('.trace-list'),
    detail: document.querySelector('.trace-detail').hidden ? null : box('.trace-detail'),
    transcriptTop: document.getElementById('transcript').scrollTop,
    overflow: document.documentElement.scrollWidth - document.documentElement.clientWidth,
    failures: document.querySelector('.trace-failures').textContent,
    selected: document.querySelector('.trace-row.selected')?.innerText.replace(/\\s+/g, ' ') ?? null,
  };
})()`;

app.whenReady().then(async () => {
  const win = new BrowserWindow({ width: 1200, height: 800, show: false, webPreferences: { backgroundThrottling: false } });
  const run = (code) => win.webContents.executeJavaScript(code);
  const pause = (ms = 450) => new Promise((resolve) => setTimeout(resolve, ms));
  await win.loadFile(path.join(dir, 'index.html'));
  await run(`document.getElementById('transcript').scrollTop = 700`);
  await pause();

  const open = await run(probe);
  assert.deepEqual(open.pane, open.stack, 'the pane covers exactly the conversation area');
  assert.equal(open.transcriptTop, 700, 'the conversation underneath keeps its layout and scroll position');
  assert.ok(open.rows > 10 && open.rows < 60, `only the visible window is rendered, got ${open.rows}`);
  assert.ok(open.cells < 140, `the timeline is windowed too, got ${open.cells}`);
  assert.ok(open.ordered, 'rows are in reading order');
  assert.ok(open.fromBottom < 2, 'opens on the newest step');
  assert.match(open.last, /Generating/);
  assert.equal(open.failures, '100 failed');
  assert.equal(open.overflow, 0);

  await run(`write('assistant_text', { text: 'All batches done' })`);
  await pause();
  const live = await run(probe);
  assert.ok(live.fromBottom < 2, 'follows new steps while the reader is at the end');

  await run(`document.querySelector('.trace-list').scrollTop = 3000`);
  await pause(150);
  await run(`write('tool_start', { callId: 'late', toolName: 'read_file', arguments: '{}' })`);
  await pause();
  const reading = await run(probe);
  assert.equal(reading.scrollTop, 3000, 'a reader who scrolled up is left where they were');
  assert.ok(reading.ordered);

  await run(`document.querySelector('.trace-failures').click()`);
  await pause(150);
  const wide = await run(probe);
  assert.match(wide.selected, /Lint 0-3/);
  assert.ok(wide.detail.left >= wide.list.right - 1, 'the inspector sits beside the list');

  // --- a live trace must not take a click, a selection or a loaded payload away from the reader
  const center = (code) => run(`(() => { const r = (${code}).getBoundingClientRect(); return { x: Math.round(r.left + r.width / 2), y: Math.round(r.top + r.height / 2) }; })()`);
  const press = async (point, between) => {
    win.webContents.sendInputEvent({ type: 'mouseMove', ...point });
    win.webContents.sendInputEvent({ type: 'mouseDown', button: 'left', clickCount: 1, ...point });
    if (between) await between();
    win.webContents.sendInputEvent({ type: 'mouseUp', button: 'left', clickCount: 1, ...point });
    await pause(120);
  };
  const key = async (keyCode) => {
    win.webContents.sendInputEvent({ type: 'keyDown', keyCode });
    win.webContents.sendInputEvent({ type: 'keyUp', keyCode });
    await pause(120);
  };
  const rowWith = (text) => `[...document.querySelectorAll('.trace-row')].find((row) => row.innerText.includes('${text}'))`;
  await press(await center(rowWith('Lint 1-1')), async () => {
    await run(`write('tool_result', { callId: 'late', toolName: 'read_file', status: 'success', durationMs: 5 }); write('assistant_text', { text: 'More' })`);
    await pause();
  });
  assert.match((await run(probe)).selected, /Lint 1-1/, 'a click that spans an update still lands');
  await run(`window.heldFacts = document.querySelector('.trace-facts'); window.heldPayload = document.querySelector('.trace-payload')`);
  await run(`write('tool_start', { callId: 'late2', toolName: 'read_file', arguments: '{}' })`);
  await pause();
  assert.ok(await run(`window.heldFacts.isConnected && window.heldPayload.isConnected`), 'the inspector is not rebuilt by unrelated steps');

  // --- searching and folding keep the step in front of the reader
  await run(`(() => { const box = document.querySelector('.trace-search-input'); box.focus(); box.value = 'Lint 42-2'; box.dispatchEvent(new Event('input')); })()`);
  await pause(250);
  await press(await center(rowWith('Lint 42-2')));
  const matchTop = (await center(rowWith('Lint 42-2'))).y;
  await run(`document.querySelector('.trace-search-input').focus()`);
  await key('Escape');
  const context = await run(probe);
  assert.ok(context.rows > 10, 'Escape in the search box lists everything again');
  assert.equal((await center(rowWith('Lint 42-2'))).y, matchTop, 'and the opened match stays where it was');
  const calls = `document.querySelectorAll('.trace-switches > button')[2]`;
  await run(`${calls}.click()`);
  await pause(120);
  assert.ok(await run(`Boolean(${rowWith('Batch 42')})`), 'folding calls stays at the reply they belong to');
  await run(`${calls}.click()`);
  await pause(120);

  // --- the timeline hands the keyboard to the list, and both survive leaving the page
  await run(`document.querySelector('.trace-track').scrollLeft = 1e6`);
  await pause(120);
  const track = await run(`(() => { const r = document.querySelector('.trace-track').getBoundingClientRect(); return { x: Math.round(r.right - 200), y: Math.round(r.top + 45) }; })()`);
  await press(track);
  const picked = (await run(probe)).selected;
  assert.ok(picked, 'a timeline click selects a step');
  await key('Down');
  assert.notEqual((await run(probe)).selected, picked, 'the arrow keys continue from it');
  await key('Escape');
  assert.equal((await run(probe)).detail, null, 'Escape closes the inspector');
  await run(`document.querySelector('.trace-track').scrollLeft = 1e6; document.querySelector('.trace-list').scrollTop = 1e6`);
  await pause(120);
  await run(`(() => { const chat = document.querySelector('.chat'); chat.remove(); window.chat = chat; })()`);
  await pause(120);
  await run(`document.body.append(window.chat)`);
  await pause(250);
  const back = await run(`(() => { const t = document.querySelector('.trace-track'); return t.scrollWidth - t.scrollLeft - t.clientWidth; })()`);
  assert.ok(back < 24, `the timeline still follows after leaving and returning, off by ${back}`);
  assert.ok((await run(probe)).fromBottom < 24, 'and so does the list');

  // --- narrow pane, starting at the end: opening a step must not scroll it away
  win.setContentSize(640, 760);
  await pause(300);
  const early = `[...document.querySelectorAll('.trace-row')].filter((row) => row.getBoundingClientRect().top > document.querySelector('.trace-list').getBoundingClientRect().top)[3]`;
  await press(await center(early));
  assert.ok(await run(`(() => { const row = document.querySelector('.trace-row.selected').getBoundingClientRect(); const list = document.querySelector('.trace-list').getBoundingClientRect(); return row.top >= list.top - 1 && row.bottom <= list.bottom + 1; })()`), 'the clicked step stays in view');
  const narrow = await run(probe);
  assert.ok(narrow.detail.top >= narrow.list.bottom - 1, 'on a narrow pane the inspector moves below the list');
  assert.ok(narrow.list.height > 100, 'and leaves the list usable');
  assert.equal(narrow.overflow, 0);

  console.log('trajectory smoke ok');
  app.exit(0);
}).catch((error) => {
  console.error(error);
  app.exit(1);
});

// Electron smoke for the assistant chip row: the turn status lives on the role line (not among the
// content chips), the chip row never wraps to a second line, and scheduler / watch calls get their
// own chips alongside thinking and tool use. Loads the real styles.css and the built transcriptView
// chip builders. Run with: .\node_modules\.bin\electron.cmd test\assistChips.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const viewScript = path.join(__dirname, '..', 'dist', 'test', 'transcriptView.js');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-assist-chips-'));
const page = path.join(dir, 'preview.html');
const fileUrl = (target) => `file:///${target.replace(/\\/g, '/')}`;

const html = `<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<link rel="stylesheet" href="${fileUrl(stylesheet)}">
<style>html, body { height: 100%; overflow: hidden; } #sidebar { min-width: 0; width: 216px; }</style>
</head><body>
<div id="app">
  <aside id="sidebar"></aside>
  <main id="main"><section id="content">
    <div class="chat" id="chat">
      <div class="chat-main" id="chat-main">
        <div class="chat-header"><span class="chat-title">Session</span></div>
        <div class="session-stack"><div class="session-view">
          <div class="transcript" id="transcript">
            <div class="msg assistant" id="msg">
              <div class="role" id="role">ASSISTANT<time class="msg-time" id="time">16:38</time><span class="turn-status busy" id="status">Running · 12s</span></div>
              <div class="bubble md" id="bubble">
                <div class="assist-chips" id="chips"></div>
                <div class="assist-panels" id="panels"></div>
                <div class="md-body"><p>Reply in one paragraph.</p></div>
              </div>
            </div>
            <div class="msg assistant" id="done-msg">
              <div class="role" id="done-role">ASSISTANT<time class="msg-time" id="done-time">16:40</time><span class="turn-status done" id="done-status">Done · 1m 5s</span></div>
              <div class="bubble md">
                <div class="assist-chips"><button class="assist-chip" type="button">▸ Thinking · 3s</button></div>
                <div class="assist-panels"></div>
                <div class="md-body"><p>Short reply.</p></div>
              </div>
            </div>
            <div class="msg assistant" id="history-msg">
              <div class="role">ASSISTANT<time class="msg-time">15:12</time></div>
              <div class="bubble md" id="history-bubble"><div class="md-body"><p>Reloaded reply.</p></div></div>
            </div>
          </div>
        </div></div>
      </div>
    </div>
  </section></main>
</div>
<script>var module = { exports: {} };</script>
<script src="${fileUrl(viewScript)}"></script>
<script>
  const tv = module.exports;
  const chips = document.getElementById('chips');
  const panels = document.getElementById('panels');
  tv.addTranscriptToggle(chips, panels, 'Thinking · 14s', document.createElement('div'));
  tv.addTranscriptToggle(chips, panels, 'Tool use (8) · 13s', document.createElement('div'));
  const state = new Map();
  tv.recordToolUse(chips, panels, state, 'scheduler', 'create · desktop-release-watch · */3 * * * *');
  tv.recordToolUse(chips, panels, state, 'watch', 'cli-20261223-102439-uls3 · current_task_run');
  tv.recordToolUse(chips, panels, state, 'skill', 'core-ai-cli-manual');
  tv.recordToolUse(chips, panels, state, 'subagent', 'explore · deepseek-flash · Find tokens');
  tv.recordToolUse(chips, panels, state, 'mcp', 'workspace:search');
  tv.recordToolUse(chips, panels, state, 'api', 'read_file');
  tv.recordToolUse(chips, panels, state, 'agent', 'researcher');
  tv.recordToolUse(chips, panels, state, 'web', 'search · core-ng');
  tv.addTranscriptToggle(chips, panels, 'Compression (1)', document.createElement('div'));
  tv.addTranscriptToggle(chips, panels, 'Memory (2)', document.createElement('div'));
  tv.addTranscriptToggle(chips, panels, 'Tasks (1)', document.createElement('div'));
  tv.addAssistantChips(document.getElementById('history-bubble'), {
    reasoning: ['Thought about the schedule.'],
    reasoningDurationMs: 3000,
    tools: [
      { callId: 'call_sched', name: 'scheduled_task', useKind: 'scheduler', status: 'success', arguments: JSON.stringify({ action: 'delete', id: '5fa151b0-a5ce-4376-884a-c9efd02427e2' }) },
      { callId: 'call_watch', name: 'watch_session', useKind: 'watch', status: 'success', arguments: JSON.stringify({ session_id: 'cli-20261223-102439-uls3', scope: 'current_turn' }) },
    ],
  });
  window.tv = tv;
</script>
</body></html>`;
writeFileSync(page, html);

function waitForLoad(win) {
  return new Promise((resolve, reject) => {
    win.webContents.once('did-finish-load', resolve);
    win.webContents.once('did-fail-load', (_event, code, description) => reject(new Error(`${code}: ${description}`)));
  });
}

const measure = `(() => {
  const box = (node) => {
    if (!node) return null;
    const r = node.getBoundingClientRect();
    return { left: r.left, right: r.right, top: r.top, bottom: r.bottom, width: r.width, height: r.height };
  };
  const role = document.getElementById('role');
  const status = document.getElementById('status');
  const time = document.getElementById('time');
  const chips = document.getElementById('chips');
  const chipNodes = [...chips.querySelectorAll('.assist-chip')];
  const chipRow = chipNodes.map((chip) => ({ text: (chip.textContent || '').trim(), cls: chip.className, box: box(chip) }));
  const chipsStyle = getComputedStyle(chips);
  const statusStyle = getComputedStyle(status);
  const statusBefore = getComputedStyle(status, '::before');
  const done = document.getElementById('done-status');
  const doneStyle = getComputedStyle(done);
  const doneBefore = getComputedStyle(done, '::before');
  return {
    role: box(role),
    time: box(time),
    status: box(status),
    statusText: status.textContent,
    statusParentId: status.parentElement?.id,
    statusInChips: chips.contains(status),
    statusStyle: {
      fontSize: statusStyle.fontSize,
      letterSpacing: statusStyle.letterSpacing,
      textTransform: statusStyle.textTransform,
      fontVariantNumeric: statusStyle.fontVariantNumeric,
      color: statusStyle.color,
      marginLeft: statusStyle.marginLeft,
      animation: statusBefore.animationName,
      beforeContent: statusBefore.content,
    },
    done: {
      transform: doneStyle.textTransform,
      beforeContent: doneBefore.content,
      color: doneStyle.color,
      inRole: done.parentElement?.id === 'done-role',
    },
    history: [...document.querySelectorAll('#history-bubble .assist-chip')].map((chip) => ({ text: (chip.textContent || '').trim(), cls: chip.className })),
    historyPanelsText: [...document.querySelectorAll('#history-bubble .assist-panel')].map((panel) => (panel.textContent || '').trim()),
    chips: {
      box: box(chips),
      flexWrap: chipsStyle.flexWrap,
      overflowX: chipsStyle.overflowX,
      scrollWidth: chips.scrollWidth,
      clientWidth: chips.clientWidth,
      count: chipNodes.length,
      rowTopSpread: Math.max(...chipRow.map((c) => c.box.top)) - Math.min(...chipRow.map((c) => c.box.top)),
      rowHeightSpread: Math.max(...chipRow.map((c) => c.box.height)) - Math.min(...chipRow.map((c) => c.box.height)),
      singleLine: chipRow.every((c) => Math.abs(c.box.top - chipRow[0].box.top) <= 1),
      chips: chipRow,
      chipStyle: chipNodes.length ? { flex: getComputedStyle(chipNodes[0]).flexGrow + ' ' + getComputedStyle(chipNodes[0]).flexShrink + ' ' + getComputedStyle(chipNodes[0]).flexBasis, whiteSpace: getComputedStyle(chipNodes[0]).whiteSpace } : null,
    },
  };
})()`;

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 1280, height: 720, useContentSize: true });
  const timeout = setTimeout(() => {
    console.error('assist chips smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;
  const js = (code) => win.webContents.executeJavaScript(code);

  const m = await js(measure);

  // Running lives on the role line, outside the content chip row.
  assert.equal(m.statusParentId, 'role', 'turn status sits on the assistant role line');
  assert.equal(m.statusInChips, false, 'turn status is not one of the content chips');
  assert.equal(m.statusText, 'Running · 12s');
  assert.ok(m.time.right <= m.status.left, 'status follows the timestamp');
  assert.ok(m.status.left >= m.role.left && m.status.right <= m.role.right, 'status stays inside the role line');
  assert.ok(m.status.top >= m.role.top - 0.5 && m.status.bottom <= m.role.bottom + 0.5, 'status stays on the role line vertically');
  assert.equal(m.statusStyle.textTransform, 'none', 'status keeps its sentence case inside the uppercase role line');
  assert.equal(m.statusStyle.fontSize, '11px');
  assert.ok(['normal', '0px'].includes(m.statusStyle.letterSpacing), `status drops the role line's letter spacing (${m.statusStyle.letterSpacing})`);
  assert.equal(m.statusStyle.fontVariantNumeric, 'tabular-nums');
  assert.equal(m.statusStyle.animation, 'spin-ring', 'running status keeps the spinner');
  assert.equal(m.statusStyle.beforeContent, '""', 'the spinner replaces the dot separator while running');

  // Finished status is also on the role line, with the plain dot separator.
  assert.equal(m.done.inRole, true);
  assert.equal(m.done.transform, 'none');
  assert.equal(m.done.beforeContent, '"·"');
  assert.notEqual(m.done.color, m.statusStyle.color, 'finished status recedes from the running colour');

  // Content chips: scheduler and watch have their own chips next to the other origins.
  assert.equal(m.chips.flexWrap, 'nowrap', 'chip row never wraps');
  assert.equal(m.chips.overflowX, 'auto', 'an overflowing chip row scrolls sideways');
  assert.equal(m.chips.chipStyle.flex, '0 0 auto', 'chips keep their natural width');
  assert.equal(m.chips.chipStyle.whiteSpace, 'nowrap', 'chip labels never wrap internally');
  assert.ok(m.chips.count >= 10, `all chips rendered (${m.chips.count})`);
  assert.ok(m.chips.singleLine, 'every chip shares one line');
  assert.ok(m.chips.rowTopSpread <= 1, `chip tops align (spread ${m.chips.rowTopSpread}px)`);
  assert.ok(m.chips.rowHeightSpread <= 1, `chip heights match (spread ${m.chips.rowHeightSpread}px)`);
  assert.ok(m.chips.scrollWidth > m.chips.clientWidth, 'many chips overflow sideways instead of wrapping');
  assert.ok(m.chips.box.height <= m.chips.chips[0].box.height + 6, `chip row stays one chip tall (${m.chips.box.height}px)`);

  const scheduler = m.chips.chips.find((chip) => chip.text.includes('Scheduler'));
  const watch = m.chips.chips.find((chip) => chip.text.includes('Watch'));
  assert.ok(scheduler, 'scheduler has its own chip');
  assert.ok(scheduler.cls.includes('scheduler-chip'));
  assert.ok(scheduler.text.includes('Scheduler (1)'), `scheduler chip counts its calls (${scheduler.text})`);
  assert.ok(watch, 'watch has its own chip');
  assert.ok(watch.cls.includes('watch-chip'));
  assert.ok(watch.text.includes('Watch (1)'), `watch chip counts its calls (${watch.text})`);

  // Clicking the scheduler chip reveals the summarized calls.
  const opened = await js(`(() => {
    const chip = [...document.querySelectorAll('#chips .assist-chip')].find((c) => c.textContent.includes('Scheduler'));
    if (chip) chip.click();
    const panels = [...document.querySelectorAll('#panels .assist-panel')].filter((p) => !p.hidden);
    return { clicked: !!chip, chipText: chip ? chip.textContent : null, open: panels.length, text: panels.map((p) => (p.textContent || '').trim()).join(' | ') };
  })()`);
  assert.ok(opened.open >= 1, `scheduler chip opens its panel (${JSON.stringify(opened)})`);
  assert.ok(opened.text.includes('create · desktop-release-watch · */3 * * * *'), `panel lists the scheduled call (${opened.text})`);

  // Reloaded transcripts build the same scheduler / watch chips through addAssistantChips.
  const historyScheduler = m.history.find((chip) => chip.cls.includes('scheduler-chip'));
  const historyWatch = m.history.find((chip) => chip.cls.includes('watch-chip'));
  assert.ok(historyScheduler, 'history render keeps the scheduler chip');
  assert.ok(historyScheduler.text.includes('Scheduler (1)'), `history scheduler chip counts the calls (${historyScheduler.text})`);
  assert.ok(historyWatch, 'history render keeps the watch chip');
  assert.ok(historyWatch.text.includes('Watch (1)'), `history watch chip counts the calls (${historyWatch.text})`);
  const historyPanels = m.historyPanelsText.join(' | ');
  assert.ok(historyPanels.includes('delete · 5fa151b0'), `history scheduler panel summarizes the call (${historyPanels})`);
  assert.ok(historyPanels.includes('cli-20261223-102439-uls3 · current_turn'), `history watch panel names the watched session (${historyPanels})`);

  win.destroy();
  console.log('assist chips smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

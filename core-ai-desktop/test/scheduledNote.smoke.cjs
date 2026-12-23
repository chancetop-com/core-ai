// Electron smoke for scheduled-task trigger hints: the engine-injected `[Scheduled task: …]`
// prompt renders as one compact line in the message column (title, task name, truncated input
// preview) instead of a full user bubble, and the full input stays hidden until clicked.
// Run with: .\node_modules\.bin\electron.cmd test\scheduledNote.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-scheduled-note-'));
const page = path.join(dir, 'preview.html');
const fileUrl = (target) => `file:///${target.replace(/\\/g, '/')}`;

const longInput = '检查 Release Desktop 0.1.114 的 run 51304929247（repo chancetop-com/core-ai）：(1) 若 status=queued/pending 且 macOS job 仍在排队：只回一行状态，不做其他事；'.repeat(3);
const escaped = (text) => text.replace(/&/g, '&amp;').replace(/</g, '&lt;');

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
            <div class="task-note scheduled-note" id="note">
              <button class="task-note-head" id="head" type="button">
                <span class="task-note-chevron" id="chevron">▸</span>
                <span class="task-note-title" id="title">Scheduled task</span>
                <span class="task-note-label" id="label">desktop-release-watch-0.1.114</span>
                <span class="scheduled-note-preview" id="preview">${escaped(longInput)}</span>
              </button>
              <div class="task-note-body" id="body" hidden><pre>${escaped(longInput)}</pre></div>
            </div>
            <div class="msg user" id="bubble"><div class="role">USER</div><div class="bubble"><div class="msg-text">${escaped('[Scheduled task: desktop-release-watch-0.1.114] ' + longInput)}</div></div></div>
            <div class="task-note scheduled-note" id="bare">
              <div class="task-note-head static">
                <span class="task-note-chevron" hidden>▸</span>
                <span class="task-note-title">Scheduled task</span>
                <span class="task-note-label">ping</span>
              </div>
            </div>
          </div>
        </div></div>
      </div>
    </div>
  </section></main>
</div>
</body></html>`;
writeFileSync(page, html);

function waitForLoad(win) {
  return new Promise((resolve, reject) => {
    win.webContents.once('did-finish-load', resolve);
    win.webContents.once('did-fail-load', (_event, code, description) => reject(new Error(`${code}: ${description}`)));
  });
}

const measure = `(() => {
  const box = (selector) => {
    const el = document.querySelector(selector);
    if (!el) return null;
    const r = el.getBoundingClientRect();
    return { left: r.left, right: r.right, top: r.top, bottom: r.bottom, width: r.width, height: r.height };
  };
  return {
    note: box('#note'),
    head: box('#head'),
    chevron: box('#chevron'),
    title: box('#title'),
    label: box('#label'),
    preview: box('#preview'),
    body: box('#body'),
    bubble: box('#bubble'),
    bare: box('#bare'),
    previewClipped: document.querySelector('#preview').scrollWidth > document.querySelector('#preview').clientWidth + 1,
    labelClipped: document.querySelector('#label').scrollWidth > document.querySelector('#label').clientWidth + 1,
    previewOverflow: getComputedStyle(document.querySelector('#preview')).textOverflow,
    previewWhiteSpace: getComputedStyle(document.querySelector('#preview')).whiteSpace,
    headFontSize: getComputedStyle(document.querySelector('#head')).fontSize,
  };
})()`;

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 1280, height: 650, useContentSize: true });
  const timeout = setTimeout(() => {
    console.error('scheduled note smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;
  const js = (code) => win.webContents.executeJavaScript(code);

  const note = await js(measure);
  assert.ok(note.note.height <= 30, `trigger hint is a single compact line (${note.note.height}px)`);
  assert.ok(note.note.height < note.bubble.height / 4, `trigger hint is far shorter than a user bubble (${note.note.height}px vs ${note.bubble.height}px)`);
  for (const [name, part] of Object.entries({ title: note.title, label: note.label, preview: note.preview })) {
    assert.ok(note.head.top <= part.top && part.bottom <= note.head.bottom + 0.5, `${name} stays inside the one-line head`);
  }
  assert.ok(note.chevron.right <= note.title.left, 'chevron leads the row');
  assert.ok(note.title.right <= note.label.left, 'task name follows the title');
  assert.ok(note.label.right <= note.preview.left, 'input preview follows the task name');
  assert.equal(note.labelClipped, false, 'task name is shown in full');
  assert.equal(note.previewClipped, true, 'long input preview is truncated with an ellipsis');
  assert.equal(note.previewOverflow, 'ellipsis');
  assert.equal(note.previewWhiteSpace, 'nowrap');
  assert.equal(note.headFontSize, '11.5px');
  assert.equal(note.body.width, 0, 'full input stays hidden while collapsed');
  assert.equal(note.body.height, 0, 'full input stays hidden while collapsed');
  assert.ok(note.note.right - note.note.left <= 900.5, 'hint sits inside the chat reading column');

  const bare = await js(`(() => {
    const el = document.getElementById('bare');
    const r = el.getBoundingClientRect();
    return { height: r.height, chevronHidden: el.querySelector('.task-note-chevron').hidden, cursor: getComputedStyle(el.querySelector('.task-note-head')).cursor };
  })()`);
  assert.ok(bare.height <= 30, `input-less trigger is still one compact line (${bare.height}px)`);
  assert.equal(bare.chevronHidden, true, 'no chevron when there is nothing to expand');
  assert.equal(bare.cursor, 'default', 'input-less trigger does not look clickable');

  await js(`document.getElementById('body').hidden = false`);
  const expanded = await js(measure);
  assert.ok(expanded.note.height > note.note.height * 2, `expanded hint grows to show the input (${expanded.note.height}px)`);
  assert.ok(expanded.body.top >= expanded.head.bottom - 0.5, 'input body sits under the hint row');

  win.destroy();
  console.log('scheduled note smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

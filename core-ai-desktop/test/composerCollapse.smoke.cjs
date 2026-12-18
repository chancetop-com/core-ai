// Electron smoke for the idle-composer collapse: loads the real styles.css and the built
// composerCollapse helper against the composer DOM shape the renderer builds, then drives focus,
// clicks and Escape and measures geometry/transition state in Chromium.
// Run with: .\node_modules\.bin\electron.cmd test\composerCollapse.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const helper = path.join(__dirname, '..', 'dist', 'test', 'composerCollapse.js');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-composer-collapse-'));
const page = path.join(dir, 'preview.html');
const fileUrl = (target) => `file:///${target.replace(/\\/g, '/')}`;

const transcriptHtml = Array.from({ length: 30 }, (_, index) =>
  `<div class="msg assistant"><div class="role">ASSISTANT</div><div class="bubble md"><div class="md-body"><p>Paragraph ${index + 1} of the agent response, long enough to fill a line and make the transcript scroll.</p></div></div></div>`).join('\n');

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
${transcriptHtml}
          </div>
        </div></div>
        <div class="composer" id="composer">
          <div class="composer-card" id="card">
            <div class="composer-input-row" id="input-row">
              <button class="composer-attach-btn" id="attach" type="button">+</button>
              <textarea id="input" rows="1"></textarea>
              <button class="composer-mic-btn" id="mic" type="button">mic</button>
            </div>
            <div class="composer-attachments" id="attachments" hidden></div>
            <div class="composer-controls-collapse" id="controls-collapse">
              <div class="composer-controls-clip" id="controls-clip">
                <div class="composer-controls" id="controls">
                  <label class="composer-notify"><input type="checkbox">Notify</label>
                  <span class="control-pair"><span class="composer-label">Model</span><select class="model-select"><option>model-a</option></select></span>
                  <span class="spacer"></span>
                  <button class="btn danger small" id="stop" type="button">Stop</button>
                  <span class="composer-status idle">idle</span>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  </section></main>
</div>
<button id="outside" type="button">outside</button>
<script>var module = { exports: {} };</script>
<script src="${fileUrl(helper)}"></script>
<script>
  window.input = document.getElementById('input');
  window.composer = document.getElementById('composer');
  window.controller = module.exports.attachComposerCollapse(composer, input, {
    expandedPlaceholder: 'Type a message — Enter to send, Shift+Enter for a new line',
    collapsedPlaceholder: 'Type a message…',
  });
  window.input.addEventListener('input', () => module.exports.fitComposerInput(composer, input));
  window.transcript = document.getElementById('transcript');
  window.stick = true;
  window.transcript.addEventListener('scroll', () => {
    const t = window.transcript;
    window.stick = t.scrollHeight - t.scrollTop - t.clientHeight < 60;
  });
  new ResizeObserver(() => {
    if (window.stick) window.transcript.scrollTop = window.transcript.scrollHeight;
  }).observe(window.transcript);
  window.transcript.scrollTop = window.transcript.scrollHeight;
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
  const rect = (selector) => document.querySelector(selector).getBoundingClientRect();
  const transcript = document.getElementById('transcript');
  const input = document.getElementById('input');
  const composer = document.getElementById('composer');
  const collapse = document.getElementById('controls-collapse');
  return {
    viewportHeight: window.innerHeight,
    collapsed: composer.classList.contains('is-collapsed'),
    placeholder: input.placeholder,
    composerHeight: rect('#composer').height,
    cardHeight: rect('#card').height,
    textareaHeight: rect('#input').height,
    textareaScrollHeight: input.scrollHeight,
    clipHeight: rect('#controls-clip').height,
    controlsHeight: rect('#controls').height,
    transcriptHeight: rect('#transcript').height,
    transcriptScrollTop: transcript.scrollTop,
    transcriptBottomGap: transcript.scrollHeight - transcript.scrollTop - transcript.clientHeight,
    active: document.activeElement ? document.activeElement.id || document.activeElement.tagName : null,
    selectionStart: input.selectionStart,
    valueLength: input.value.length,
    gridRows: getComputedStyle(collapse).gridTemplateRows,
    textareaTransition: getComputedStyle(input).transitionDuration,
    controlsTransition: getComputedStyle(collapse).transitionDuration,
    textareaMinHeight: getComputedStyle(input).minHeight,
    controlsOverflow: getComputedStyle(document.getElementById('controls-clip')).overflow,
  };
})()`;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function near(actual, expected, tolerance = 1.5) {
  return Math.abs(actual - expected) <= tolerance;
}

async function main() {
  await app.whenReady();
  // A visible window is required for element focus and focusout events to behave like the app.
  const win = new BrowserWindow({ show: true, width: 1200, height: 900, webPreferences: { backgroundThrottling: false } });
  const timeout = setTimeout(() => {
    console.error('composer collapse smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;
  const js = (code) => win.webContents.executeJavaScript(code);

  await sleep(350);
  const initial = await js(measure);
  assert.equal(initial.collapsed, true, 'composer starts collapsed');
  assert.equal(initial.placeholder, 'Type a message…', 'collapsed placeholder is the short one');
  assert.ok(initial.composerHeight < 70 && initial.composerHeight > 44, `collapsed composer is a flat bar (${initial.composerHeight}px)`);
  assert.ok(near(initial.cardHeight, 38, 1), `collapsed card is one row plus borders (${initial.cardHeight}px)`);
  assert.ok(near(initial.textareaHeight, 22, 1), `collapsed textarea is a single line (${initial.textareaHeight}px)`);
  assert.equal(initial.clipHeight, 0, 'controls clip takes no height');
  assert.equal(initial.gridRows, '0px', 'controls grid row is collapsed');
  assert.equal(initial.controlsOverflow, 'hidden', 'controls clip hides the folded row');
  assert.equal(initial.controlsTransition, '0.18s', 'controls fold animates');
  assert.ok(initial.textareaTransition.split(',').every((value) => value.trim() === '0.18s'), `textarea height animates (${initial.textareaTransition})`);
  assert.ok(initial.transcriptHeight > 400 && initial.transcriptHeight > initial.viewportHeight * 0.6,
    `transcript owns the window height (${initial.transcriptHeight}px of ${initial.viewportHeight}px)`);
  assert.ok(initial.transcriptBottomGap < 2, `transcript starts at the bottom (${initial.transcriptBottomGap})`);
  const collapsedComposerHeight = initial.composerHeight;
  const collapsedTranscriptHeight = initial.transcriptHeight;

  await js(`document.getElementById('input').focus()`);
  const focusing = await js(measure);
  assert.equal(focusing.collapsed, false, 'focus expands the composer');
  assert.equal(focusing.placeholder, 'Type a message — Enter to send, Shift+Enter for a new line', 'expanded placeholder restores the keyboard hint');
  assert.equal(focusing.active, 'input', 'textarea keeps focus');
  await sleep(280);
  const expanded = await js(measure);
  assert.ok(expanded.composerHeight >= 180, `expanded composer matches the full editing surface (${expanded.composerHeight}px)`);
  assert.ok(near(expanded.textareaHeight, 120, 1), `expanded textarea is its old 120px minimum (${expanded.textareaHeight}px)`);
  assert.equal(expanded.textareaMinHeight, '120px', 'expanded textarea keeps its CSS minimum');
  assert.ok(expanded.clipHeight > 20, `controls row is visible (${expanded.clipHeight}px)`);
  assert.equal(expanded.clipHeight, expanded.controlsHeight, 'controls render at their natural height');
  assert.ok(expanded.composerHeight - collapsedComposerHeight >= 120,
    `collapsing frees real reading space (${expanded.composerHeight - collapsedComposerHeight}px)`);
  assert.ok(near(collapsedTranscriptHeight - expanded.transcriptHeight, expanded.composerHeight - collapsedComposerHeight, 3),
    `transcript height gain equals composer height loss (transcript ${collapsedTranscriptHeight}->${expanded.transcriptHeight}, composer ${collapsedComposerHeight}->${expanded.composerHeight})`);
  assert.ok(expanded.transcriptBottomGap < 2, `a bottom-following reader stays pinned on expand (${expanded.transcriptBottomGap})`);

  await js(`document.getElementById('outside').focus()`);
  await sleep(280);
  const blurred = await js(measure);
  assert.equal(blurred.collapsed, true, 'focus moving outside collapses the composer');
  assert.equal(blurred.placeholder, 'Type a message…', 'short placeholder returns');
  assert.ok(near(blurred.composerHeight, collapsedComposerHeight, 1), 'collapsed height restores');
  assert.ok(near(blurred.transcriptHeight, collapsedTranscriptHeight, 1), 'transcript height restores');
  assert.ok(blurred.transcriptBottomGap < 2, `sticky transcript stays pinned when the composer shrinks (${blurred.transcriptBottomGap})`);

  await js(`(() => {
    const input = document.getElementById('input');
    input.value = 'first line\\nsecond line';
    window.__clickEvent = new MouseEvent('mousedown', { bubbles: true, cancelable: true, button: 0 });
    document.getElementById('card').dispatchEvent(window.__clickEvent);
  })()`);
  const clicked = await js(measure);
  assert.equal(clicked.collapsed, false, 'clicking the collapsed bar expands it');
  assert.equal(clicked.active, 'input', 'clicking the collapsed bar focuses the textarea');
  assert.equal(clicked.selectionStart, clicked.valueLength, 'caret lands at the end of the draft');
  assert.equal(await js('window.__clickEvent.defaultPrevented'), true, 'bar click is consumed by the composer');
  await sleep(280);

  const grown = await js(`(() => {
    const input = document.getElementById('input');
    input.value = Array.from({ length: 30 }, (_, i) => 'line ' + i).join('\\n');
    input.dispatchEvent(new Event('input', { bubbles: true }));
    return new Promise((resolve) => setTimeout(() => resolve(input.getBoundingClientRect().height), 260));
  })()`);
  assert.ok(near(grown, 360, 2), `a tall draft grows to the 360px cap (${grown}px)`);

  await js(`document.getElementById('input').dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }))`);
  const escaped = await js(measure);
  assert.equal(escaped.collapsed, true, 'Escape collapses the composer');
  assert.notEqual(escaped.active, 'input', 'Escape releases focus');
  await sleep(280);
  const afterEscape = await js(measure);
  assert.ok(near(afterEscape.textareaHeight, 22, 1), `collapsed textarea returns to one line (${afterEscape.textareaHeight}px)`);
  assert.equal(afterEscape.valueLength, escaped.valueLength, 'collapsing keeps the draft');
  assert.equal(afterEscape.transcriptBottomGap < 2, true, 'transcript stays pinned at the bottom');

  await js(`document.getElementById('input').focus()`);
  await sleep(280);
  const regrown = await js(measure);
  assert.ok(near(regrown.textareaHeight, 360, 2), `draft height returns when refocused (${regrown.textareaHeight}px)`);
  const draftLength = await js(`Array.from({ length: 30 }, (_, i) => 'line ' + i).join('\\n').length`);
  assert.equal(regrown.valueLength, draftLength, 'draft content survives collapse/expand');

  await js(`document.getElementById('outside').focus()`);
  await sleep(260);
  await js(`(() => {
    window.__attachEvent = new MouseEvent('mousedown', { bubbles: true, cancelable: true, button: 0 });
    document.getElementById('attach').dispatchEvent(window.__attachEvent);
  })()`);
  assert.equal(await js('window.__attachEvent.defaultPrevented'), false, 'button mousedown keeps its default behavior');
  const afterAttachDown = await js(measure);
  assert.notEqual(afterAttachDown.active, 'input', 'clicking the + control is not hijacked into focusing the textarea');
  assert.equal(afterAttachDown.collapsed, true, 'the composer stays collapsed until the button itself takes focus');
  await js(`document.getElementById('attach').focus()`);
  assert.equal((await js(measure)).collapsed, false, 'focus on a composer control expands it');

  win.destroy();
  console.log('composer collapse smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

// Electron smoke for the composer layout: loads the real styles.css against the composer DOM the
// renderer builds and checks the ChatGPT-style input row (+, text, thinking level, voice), the
// ghost icon buttons, and the single-line controls row at the default composer width.
// Run with: .\node_modules\.bin\electron.cmd test\composerLayout.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-composer-layout-'));
const page = path.join(dir, 'preview.html');
const fileUrl = (target) => `file:///${target.replace(/\\/g, '/')}`;

const ic = (cls) => `<svg class="ic ${cls || ''}" viewBox="0 0 24 24"></svg>`;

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
        <div class="session-stack"><div class="session-view"><div class="transcript"></div></div></div>
        <div class="composer" id="composer">
          <div class="composer-card" id="card">
            <div class="composer-input-row" id="input-row">
              <button class="composer-attach-btn" id="attach" type="button">${ic()}</button>
              <textarea id="input" rows="1"></textarea>
              <span class="composer-thinking" id="thinking">${ic('lightbulb')}<select class="thinking-select" id="thinking-select"><option>none</option><option>low</option><option>high</option><option selected>max</option><option>off</option></select>${ic('chevron-down')}</span>
              <button class="composer-mic-btn" id="mic" type="button">${ic()}</button>
            </div>
            <div class="composer-attachments" id="attachments" hidden></div>
            <div class="composer-controls-collapse" id="controls-collapse">
              <div class="composer-controls-clip" id="controls-clip">
                <div class="composer-controls" id="controls">
                  <label class="composer-notify"><input type="checkbox">Notify</label>
                  <button class="composer-notify-channel" id="channel" type="button">微信</button>
                  <span class="control-pair" id="workspace-pair"><span class="composer-label">Workspace</span><select class="workspace-select"><option>D:\\core-ai</option></select></span>
                  <span class="control-pair" id="model-pair"><span class="composer-label">Model</span><select class="model-select"><option>deepseek-flash</option></select></span>
                  <span class="spacer"></span>
                  <span class="control-pair" id="policy-pair"><span class="composer-label">Permissions</span><select class="policy-select"><option>full</option></select></span>
                  <button class="btn danger small" id="stop" type="button">Stop</button>
                  <span class="composer-status idle" id="status">idle</span>
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>
      <div class="right-dock" id="dock" hidden></div>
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
    return { left: r.left, right: r.right, top: r.top, bottom: r.bottom, width: r.width, height: r.height, centerY: r.top + r.height / 2 };
  };
  const style = (selector, pseudo) => {
    const s = getComputedStyle(document.querySelector(selector), pseudo || null);
    return { borderTopWidth: s.borderTopWidth, borderTopStyle: s.borderTopStyle, backgroundColor: s.backgroundColor, borderRadius: s.borderRadius, appearance: s.appearance, fontSize: s.fontSize, color: s.color };
  };
  const controls = document.getElementById('controls');
  const children = [...controls.children].map((c) => {
    const r = c.getBoundingClientRect();
    const s = getComputedStyle(c);
    return { cls: c.className, text: (c.textContent || '').trim().slice(0, 16), top: r.top, height: r.height, width: r.width, display: s.display };
  }).filter((c) => c.display !== 'none' && c.width > 0 && c.height > 0);
  return {
    inputRowOrder: [...document.getElementById('input-row').children].map((c) => c.className || c.tagName),
    attach: box('#attach'),
    input: box('#input'),
    thinking: box('#thinking'),
    thinkingSelect: box('#thinking-select'),
    mic: box('#mic'),
    attachStyle: style('#attach'),
    micStyle: style('#mic'),
    thinkingSelectStyle: style('#thinking-select'),
    controls: box('#controls'),
    controlsHeight: controls.getBoundingClientRect().height,
    controlsRowSpread: Math.max(...children.map((c) => c.top)) - Math.min(...children.map((c) => c.top)),
    controlsChildren: children,
    card: box('#card'),
  };
})()`;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function near(actual, expected, tolerance = 1.5) {
  return Math.abs(actual - expected) <= tolerance;
}

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 1260, height: 700, useContentSize: true });
  const timeout = setTimeout(() => {
    console.error('composer layout smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;
  const js = (code) => win.webContents.executeJavaScript(code);

  await js(`document.getElementById('composer').dispatchEvent(new FocusEvent('focusin', { bubbles: true }))`);
  await sleep(300);
  const expanded = await js(measure);

  assert.deepEqual(expanded.inputRowOrder, ['composer-attach-btn', 'TEXTAREA', 'composer-thinking', 'composer-mic-btn'],
    'input row reads + , textarea, thinking level, voice');
  assert.ok(expanded.thinking.right <= expanded.mic.left, 'thinking sits before the voice button');
  assert.ok(expanded.input.right <= expanded.thinking.left, 'thinking sits after the textarea');
  assert.ok(near(expanded.thinking.centerY, expanded.mic.centerY, 4), 'thinking and voice share the row centre');
  assert.ok(near(expanded.attach.centerY, expanded.mic.centerY, 4), 'attach and voice share the row centre');

  assert.equal(expanded.attachStyle.borderTopWidth, '0px', 'attach button has no ring');
  assert.equal(expanded.attachStyle.backgroundColor, 'rgba(0, 0, 0, 0)', 'attach button is transparent');
  assert.equal(expanded.micStyle.borderTopWidth, '0px', 'voice button has no ring');
  assert.equal(expanded.micStyle.backgroundColor, 'rgba(0, 0, 0, 0)', 'voice button is transparent');
  assert.equal(expanded.thinkingSelectStyle.borderTopWidth, '0px', 'thinking select has no border');
  assert.equal(expanded.thinkingSelectStyle.backgroundColor, 'rgba(0, 0, 0, 0)', 'thinking select is transparent');
  assert.equal(expanded.thinkingSelectStyle.appearance, 'none', 'thinking select drops the native arrow (the chevron glyph replaces it)');
  assert.equal(expanded.thinkingSelectStyle.fontSize, '12px', 'thinking select uses the compact 12px size');

  assert.ok(near(expanded.card.width, 760), `composer card stays 760px (${expanded.card.width}px)`);
  assert.ok(expanded.controlsChildren.length >= 7, 'controls row keeps every control visible');
  assert.ok(expanded.controlsRowSpread <= 14, `controls row stays on one line with the notify channel chip (spread ${expanded.controlsRowSpread}px)`);
  assert.ok(expanded.controlsHeight <= 40, `controls row is one line tall (${expanded.controlsHeight}px)`);

  // Without the channel chip the row also stays on one line.
  await js(`document.getElementById('channel').remove()`);
  await sleep(80);
  const noChip = await js(measure);
  assert.ok(noChip.controlsRowSpread <= 14, `controls row stays on one line without the chip (spread ${noChip.controlsRowSpread}px)`);

  // Idle (collapsed) bar keeps the thinking control in the input row and stays a single compact bar.
  await js(`document.getElementById('composer').dispatchEvent(new FocusEvent('focusout', { bubbles: true }))`);
  await sleep(260);
  await js(`document.getElementById('composer').classList.add('is-collapsed')`);
  await sleep(220);
  const collapsed = await js(measure);
  assert.ok(near(collapsed.card.height, 38, 1.5), `collapsed bar stays one row tall (${collapsed.card.height}px)`);
  assert.ok(collapsed.thinking.height <= collapsed.mic.height + 1, `collapsed thinking fits the bar height (${collapsed.thinking.height}px vs ${collapsed.mic.height}px)`);
  assert.ok(near(collapsed.thinking.centerY, collapsed.mic.centerY, 4), 'collapsed thinking stays centred with the voice button');

  win.destroy();
  console.log('composer layout smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

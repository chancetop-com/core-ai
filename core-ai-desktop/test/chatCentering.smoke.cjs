// Electron smoke for the centered chat reading column: loads the real styles.css against the
// chat DOM shape the renderer builds and measures the transcript, composer and chat banners with
// the right dock closed and open. Run with:
// .\node_modules\.bin\electron.cmd test\chatCentering.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-chat-centering-'));
const page = path.join(dir, 'preview.html');
const fileUrl = (target) => `file:///${target.replace(/\\/g, '/')}`;

const messages = [
  '<div class="msg user" id="user-msg"><div class="role">USER</div><div class="bubble"><div class="msg-text">Question</div></div></div>',
  '<div class="msg assistant" id="assistant-msg"><div class="role">ASSISTANT</div><div class="bubble md"><div class="md-body"><p>Reply in one paragraph.</p></div></div></div>',
].join('\n');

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
        <div class="chat-header"><span class="chat-title">Session</span>
          <div class="dock-toggles" id="dock-toggles">
            <button class="browser-toggle" id="browser-toggle" type="button"><span class="browser-toggle-label">Browser</span><span class="browser-dot on"></span></button>
            <button class="browser-toggle" id="artifacts-toggle" type="button"><span class="browser-toggle-label">Artifacts</span><span class="browser-dot"></span></button>
          </div>
        </div>
        <div class="session-stack"><div class="session-view" id="session-view">
          <div class="transcript" id="transcript">
${messages}
          </div>
          <div class="approval-bar" id="approval" hidden>approval</div>
        </div></div>
        <div class="workspace-trust-banner" id="trust" hidden>trust</div>
        <div class="composer is-collapsed" id="composer">
          <div class="composer-card" id="card">
            <div class="composer-input-row">
              <button class="composer-attach-btn" type="button">+</button>
              <textarea id="input" rows="1"></textarea>
              <button class="composer-mic-btn" type="button">mic</button>
            </div>
          </div>
        </div>
      </div>
      <div class="right-dock" id="dock" hidden>
        <div class="right-dock-tabs" id="dock-tabs">
          <button class="right-dock-tab" id="browser-tab" type="button"><span>Browser</span><span class="browser-dot on"></span></button>
          <button class="right-dock-tab active" id="artifacts-tab" type="button"><span>Artifacts</span><span class="browser-dot"></span></button>
        </div>
        <div class="browser-panel"><div class="browser-toolbar"></div><div class="browser-body"></div></div>
        <div class="artifact-panel" id="artifact-panel"><div class="artifact-head"></div><div class="artifact-preview"></div></div>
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
    return { left: r.left, right: r.right, width: r.width, height: r.height, center: r.left + r.width / 2 };
  };
  const transcript = document.getElementById('transcript');
  const style = getComputedStyle(transcript);
  const rect = transcript.getBoundingClientRect();
  const padLeft = parseFloat(style.paddingLeft);
  const padRight = parseFloat(style.paddingRight);
  const scrollbar = transcript.offsetWidth - transcript.clientWidth;
  const column = {
    left: rect.left + padLeft,
    width: transcript.clientWidth - padLeft - padRight,
    center: rect.left + padLeft + (transcript.clientWidth - padLeft - padRight) / 2,
  };
  const composerStyle = getComputedStyle(document.getElementById('composer'));
  const artifactStrip = getComputedStyle(document.getElementById('artifact-panel'), '::after');
  const metrics = (selector) => {
    const el = document.querySelector(selector);
    if (!el) return null;
    const s = getComputedStyle(el);
    const r = el.getBoundingClientRect();
    return {
      display: s.display,
      top: r.top, bottom: r.bottom, width: r.width, height: r.height,
      padding: s.padding,
      fontSize: s.fontSize,
      fontFamily: s.fontFamily,
      borderTopWidth: s.borderTopWidth,
      borderTopColor: s.borderTopColor,
      borderRadius: s.borderRadius,
      gap: s.columnGap,
    };
  };
  return {
    toggles: metrics('#dock-toggles'),
    browserToggle: metrics('#browser-toggle'),
    artifactsToggle: metrics('#artifacts-toggle'),
    browserTab: metrics('#browser-tab'),
    artifactsTab: metrics('#artifacts-tab'),
    viewportWidth: window.innerWidth,
    composerBackground: composerStyle.backgroundColor,
    composerBorderTop: composerStyle.borderTopWidth,
    artifactStripBackground: artifactStrip.backgroundColor,
    artifactStripBorderTop: artifactStrip.borderTopWidth,
    chatMain: box('#chat-main'),
    dock: box('#dock'),
    dockHidden: document.getElementById('dock').hidden,
    transcript: box('#transcript'),
    padLeft,
    padRight,
    scrollbar,
    column,
    userMsg: box('#user-msg'),
    assistantMsg: box('#assistant-msg'),
    composer: box('#composer'),
    card: box('#card'),
    approval: box('#approval'),
    trust: box('#trust'),
  };
})()`;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function near(actual, expected, tolerance = 1.5) {
  return Math.abs(actual - expected) <= tolerance;
}

function assertCentered(result, width, label) {
  assert.ok(near(result.assistantMsg.width, width), `${label}: message column is ${width}px (${result.assistantMsg.width}px)`);
  assert.ok(near(result.card.width, width), `${label}: composer card matches the column width (${result.card.width}px)`);
  assert.ok(near(result.assistantMsg.center, result.chatMain.center), `${label}: message column is centered (${result.assistantMsg.center} vs ${result.chatMain.center})`);
  assert.ok(near(result.card.center, result.chatMain.center), `${label}: composer card is centered (${result.card.center} vs ${result.chatMain.center})`);
  assert.ok(near(result.assistantMsg.left, result.card.left), `${label}: composer aligns with the message column (${result.card.left} vs ${result.assistantMsg.left})`);
  assert.ok(near(result.userMsg.right, result.assistantMsg.right), `${label}: user message hugs the same column edge`);
}

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 1260, height: 600, useContentSize: true });
  const timeout = setTimeout(() => {
    console.error('chat centering smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;
  const js = (code) => win.webContents.executeJavaScript(code);
  const resize = async (width, height) => {
    win.setContentSize(width, height);
    await sleep(260);
  };

  await sleep(100);
  const wide = await js(measure);
  assert.equal(wide.dockHidden, true, 'right dock starts closed');
  assert.equal(wide.composerBackground, 'rgba(0, 0, 0, 0)', 'composer floats on the chat background without a bar');
  assert.equal(wide.composerBorderTop, '0px', 'composer has no top rule separating it from the chat');
  assert.equal(wide.artifactStripBackground, 'rgba(0, 0, 0, 0)', 'artifact panel bottom strip is transparent');
  assert.equal(wide.artifactStripBorderTop, '0px', 'artifact panel bottom strip has no rule');
  assert.notEqual(wide.toggles.display, 'none', 'dock closed: header toggles are the dock controls');
  assert.equal(wide.browserToggle.height, 30, 'header toggle is 30px tall like a dock tab');
  assert.equal(wide.browserToggle.borderTopColor, 'rgba(0, 0, 0, 0)', 'header toggle has no button box');
  assert.ok(near(wide.browserToggle.bottom, 39), `header toggle sits on the header rule (${wide.browserToggle.bottom})`);
  assert.ok(near(wide.chatMain.width, wide.viewportWidth - 216), `chat pane owns the window minus the sidebar (${wide.chatMain.width}px)`);
  assert.ok(wide.chatMain.width > 944, `window is wide enough for the centered column (${wide.chatMain.width}px)`);
  assertCentered(wide, 900, 'dock closed, wide window');
  const widePad = (wide.chatMain.width - 900) / 2;
  assert.ok(near(wide.padLeft, widePad) && near(wide.padRight, widePad), `transcript centers its 900px column (${wide.padLeft}/${wide.padRight})`);

  await js(`document.getElementById('approval').hidden = false; document.getElementById('trust').hidden = false;`);
  await sleep(80);
  const banners = await js(measure);
  assert.ok(near(banners.approval.width, 900), `approval bar joins the column width (${banners.approval.width}px)`);
  assert.ok(near(banners.approval.center, banners.chatMain.center), 'approval bar is centered');
  assert.ok(near(banners.trust.width, 900), `workspace banner joins the column width (${banners.trust.width}px)`);
  assert.ok(near(banners.trust.center, banners.chatMain.center), 'workspace banner is centered');
  await js(`document.getElementById('approval').hidden = true; document.getElementById('trust').hidden = true;`);

  await js(`document.getElementById('dock').hidden = false;`);
  await sleep(320);
  const docked = await js(measure);
  assert.equal(docked.dockHidden, false, 'right dock is open');
  assert.equal(docked.toggles.display, 'none', 'dock open: its tab strip replaces the header toggles');
  for (const key of ['height', 'padding', 'fontSize', 'fontFamily', 'borderTopWidth', 'borderRadius', 'gap']) {
    assert.equal(docked.browserTab[key], wide.browserToggle[key], `Browser tab and toggle share ${key} (${docked.browserTab[key]} vs ${wide.browserToggle[key]})`);
    assert.equal(docked.artifactsTab[key], wide.artifactsToggle[key], `Artifacts tab and toggle share ${key} (${docked.artifactsTab[key]} vs ${wide.artifactsToggle[key]})`);
  }
  assert.equal(docked.browserTab.borderTopColor, wide.browserToggle.borderTopColor, 'inactive tab has the toggle’s frameless border');
  assert.equal(wide.artifactsToggle.borderTopColor, 'rgba(0, 0, 0, 0)', 'header toggle never grows a button box');
  assert.ok(near(docked.browserTab.width, wide.browserToggle.width), `Browser tab and toggle are the same width (${docked.browserTab.width} vs ${wide.browserToggle.width})`);
  assert.ok(near(docked.artifactsTab.width, wide.artifactsToggle.width), `Artifacts tab and toggle are the same width (${docked.artifactsTab.width} vs ${wide.artifactsToggle.width})`);
  assert.ok(near(docked.browserTab.bottom, wide.browserToggle.bottom), `inactive tab and toggle end on the same line (${docked.browserTab.bottom} vs ${wide.browserToggle.bottom})`);
  assert.ok(docked.chatMain.width < 944, `dock narrows the chat pane (${docked.chatMain.width}px)`);
  assert.ok(near(docked.assistantMsg.width, docked.chatMain.width - 44), `narrow pane keeps the 22px gutters (${docked.assistantMsg.width}px)`);
  assert.ok(near(docked.assistantMsg.left, docked.chatMain.left + 22), 'narrow pane column starts at the gutter');
  assert.ok(near(docked.card.width, docked.chatMain.width - 28), `narrow pane composer keeps the 14px gutters (${docked.card.width}px)`);
  assert.ok(near(docked.card.left, docked.chatMain.left + 14), 'narrow pane composer starts at the gutter');

  await js(`document.getElementById('dock').hidden = true;`);
  await resize(1200, 600);
  const medium = await js(measure);
  assert.notEqual(medium.toggles.display, 'none', 'closing the dock brings the header toggles back');
  assert.ok(near(medium.chatMain.width, medium.viewportWidth - 216), `chat pane resizes with the window (${medium.chatMain.width}px)`);
  assert.ok(medium.chatMain.width > 944, `medium window still has room for the centered column (${medium.chatMain.width}px)`);
  assertCentered(medium, 900, 'dock closed, medium window');

  await resize(1000, 600);
  const narrow = await js(measure);
  assert.ok(narrow.chatMain.width < 944, `narrow window chat pane (${narrow.chatMain.width}px)`);
  assert.ok(near(narrow.assistantMsg.width, narrow.chatMain.width - 44), `narrow window falls back to the transcript gutters (${narrow.assistantMsg.width}px)`);
  assert.ok(near(narrow.assistantMsg.left, narrow.chatMain.left + 22), 'narrow window column starts at the gutter');
  assert.ok(near(narrow.card.width, narrow.chatMain.width - 28), `narrow window composer falls back to its gutters (${narrow.card.width}px)`);

  await resize(1260, 600);
  await js(`(() => {
    const transcript = document.getElementById('transcript');
    for (let i = 0; i < 30; i += 1) {
      const msg = document.createElement('div');
      msg.className = 'msg assistant';
      msg.innerHTML = '<div class="role">ASSISTANT</div><div class="bubble md"><div class="md-body"><p>Paragraph ' + i + '</p></div></div>';
      transcript.append(msg);
    }
  })()`);
  await sleep(120);
  const scrolled = await js(measure);
  assert.ok(scrolled.scrollbar > 0, `long transcript shows a scrollbar (${scrolled.scrollbar}px)`);
  assert.ok(scrolled.assistantMsg.width >= 880 && scrolled.assistantMsg.width <= 900, `scrollbar only trims the column (${scrolled.assistantMsg.width}px)`);
  assert.ok(near(scrolled.column.center, scrolled.chatMain.center, 6), `scrolled column stays centered (${scrolled.column.center} vs ${scrolled.chatMain.center})`);
  assert.ok(near(scrolled.card.width, 900), 'composer card stays 900px while the transcript scrolls');

  win.destroy();
  console.log('chat centering smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

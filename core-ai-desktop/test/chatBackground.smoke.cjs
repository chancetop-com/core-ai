// Electron smoke for the chat background layer: the .session-view::before image plate belongs to
// the conversation frame only (not the header/composer), message bubbles turn translucent at
// --chat-msg-opacity when html.chat-bg-on is set,
// transcript chrome without a bubble gets a readable plaque, and the settings controls carry both
// opacity sliders. Run with:
// .\node_modules\.bin\electron.cmd test\chatBackground.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-chat-bg-smoke-'));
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
    <div class="chat">
      <div class="chat-main" id="chat-main">
        <div class="chat-header" id="header"><span class="chat-title">Session</span></div>
        <div class="session-stack"><div class="session-view" id="session-view">
          <div class="transcript" id="transcript">
            <div class="msg user" id="user-msg">
              <div class="role" id="user-role">USER<span class="msg-time">14:01</span></div>
              <div class="bubble" id="user-bubble"><div class="msg-text" id="user-text">Hello there</div></div>
              <div class="msg-actions"><button class="msg-action" id="user-action" type="button">Copy</button></div>
            </div>
            <div class="msg assistant" id="assistant-msg">
              <div class="role" id="assistant-role">ASSISTANT<span class="msg-time">14:01</span><span class="turn-status busy" id="assistant-status">Running · 13s</span></div>
              <div class="bubble md" id="assistant-bubble"><div class="md-body" id="assistant-text"><p>A reply over the background.</p></div></div>
              <div class="msg-actions"><button class="msg-action" id="assistant-action" type="button">Copy</button></div>
              <div class="turn-summary" id="turn-summary">✦ 13s | Waiting · 4s | 120,344 tokens</div>
            </div>
            <div class="default-hint" id="default-hint"><div class="big">new session</div><div>Created with your first message.</div><div class="mono">C:\\workspace</div></div>
            <div class="task-note scheduled-note" id="task-note"><button class="task-note-head" type="button"><span class="task-note-chevron">▸</span><span class="task-note-title">Scheduled task</span><span class="task-note-label">daily-digest</span></button></div>
            <div class="system-note" id="system-note">note</div>
            <div class="notice" id="notice">notice</div>
            <button class="load-earlier" id="load-earlier" type="button">Load earlier</button>
          </div>
        </div></div>
        <div class="composer is-collapsed" id="composer"><div class="composer-card" id="card"><textarea rows="1"></textarea></div></div>
      </div>
      <div class="right-dock" id="dock" hidden><div class="right-dock-tabs"></div></div>
    </div>
  </section></main>
</div>
<div class="panel" id="settings-panel">
  <h2>Chat background</h2>
  <div class="chat-bg-setting" id="chat-bg-setting">
    <div class="chat-bg-preview has-image" id="chat-bg-preview">
      <div class="chat-bg-preview-image" id="chat-bg-preview-image"></div>
      <div class="chat-bg-preview-bubble" id="chat-bg-preview-bubble">Aa</div>
      <span class="chat-bg-preview-empty">No image</span>
    </div>
    <div class="chat-bg-controls">
      <div class="chat-bg-file">
        <button class="btn small primary" id="chat-bg-choose" type="button">Change image…</button>
        <button class="btn small" id="chat-bg-remove" type="button">Remove</button>
        <span class="chat-bg-name" id="chat-bg-name">sunset.jpg</span>
      </div>
      <label class="chat-bg-opacity">
        <span class="chat-bg-opacity-label">Image opacity</span>
        <input id="chat-bg-image-slider" type="range" min="0" max="100" value="60">
        <span class="chat-bg-opacity-value" id="chat-bg-image-value">60%</span>
      </label>
      <label class="chat-bg-opacity">
        <span class="chat-bg-opacity-label">Message opacity</span>
        <input id="chat-bg-message-slider" type="range" min="0" max="100" value="80">
        <span class="chat-bg-opacity-value" id="chat-bg-message-value">80%</span>
      </label>
    </div>
  </div>
</div>
<div class="chat-bg-menu" id="chat-bg-menu" role="menu" style="left: 300px; top: 200px;">
  <button class="chat-bg-menu-item" id="chat-bg-menu-choose" type="button" role="menuitem"><svg class="ic" id="chat-bg-menu-icon"></svg><span>Change background image…</span></button>
  <button class="chat-bg-menu-item danger" id="chat-bg-menu-remove" type="button" role="menuitem"><svg class="ic"></svg><span>Remove background image</span></button>
</div>
</body></html>`;
writeFileSync(page, html);

function waitForLoad(win) {
  return new Promise((resolve, reject) => {
    win.webContents.once('did-finish-load', resolve);
    win.webContents.once('did-fail-load', (_event, code, description) => reject(new Error(`${code}: ${description}`)));
  });
}

function parseColor(value) {
  let match = /^rgba?\(([^)]+)\)$/.exec(value);
  if (match) {
    const parts = match[1].split(/[,\s/]+/).filter(Boolean).map(Number);
    return { r: parts[0], g: parts[1], b: parts[2] === undefined ? parts[0] : parts[2], a: parts[3] === undefined ? 1 : parts[3] };
  }
  match = /^color\(srgb\s+([\d.]+)\s+([\d.]+)\s+([\d.]+)(?:\s*\/\s*([\d.]+))?\)$/.exec(value);
  if (match) {
    return { r: Math.round(Number(match[1]) * 255), g: Math.round(Number(match[2]) * 255), b: Math.round(Number(match[3]) * 255), a: match[4] === undefined ? 1 : Number(match[4]) };
  }
  throw new Error(`unrecognized computed color: ${value}`);
}

function near(actual, expected, tolerance = 1.5) {
  return Math.abs(actual - expected) <= tolerance;
}

function assertRgba(value, expected, alpha, label) {
  const color = parseColor(value);
  if (alpha > 0) assert.deepEqual([color.r, color.g, color.b], expected, `${label} rgb (${value})`);
  assert.ok(near(color.a, alpha, 0.011), `${label} alpha ${alpha} (${value})`);
}

const measure = `(() => {
  const chatMain = document.getElementById('chat-main');
  const sessionView = document.getElementById('session-view');
  const plate = getComputedStyle(sessionView, '::before');
  const rect = sessionView.getBoundingClientRect();
  const mainRect = chatMain.getBoundingClientRect();
  const headerRect = document.getElementById('header').getBoundingClientRect();
  const composerRect = document.getElementById('composer').getBoundingClientRect();
  const style = (id) => getComputedStyle(document.getElementById(id));
  const box = (id) => {
    const r = document.getElementById(id).getBoundingClientRect();
    return { left: r.left, top: r.top, width: r.width, height: r.height };
  };
  const rootStyle = getComputedStyle(document.documentElement);
  return {
    sheet: [...document.styleSheets].some((s) => { try { return [...s.cssRules].some((r) => r.selectorText === '.session-view::before'); } catch { return false; } }),
    htmlClass: document.documentElement.className,
    rootVars: {
      bgImage: rootStyle.getPropertyValue('--chat-bg-image').trim(),
      bgOpacity: rootStyle.getPropertyValue('--chat-bg-opacity').trim(),
      msgOpacity: rootStyle.getPropertyValue('--chat-msg-opacity').trim(),
    },
    chatMain: { left: mainRect.left, top: mainRect.top, width: mainRect.width, height: mainRect.height, position: getComputedStyle(chatMain).position, bg: getComputedStyle(chatMain).backgroundColor },
    header: { top: headerRect.top, bottom: headerRect.bottom },
    composer: { top: composerRect.top, bottom: composerRect.bottom },
    sessionView: { left: rect.left, top: rect.top, width: rect.width, height: rect.height, position: getComputedStyle(sessionView).position, isolation: getComputedStyle(sessionView).isolation, bg: getComputedStyle(sessionView).backgroundColor },
    plate: {
      content: plate.content,
      position: plate.position,
      top: plate.top,
      left: plate.left,
      width: plate.width,
      height: plate.height,
      zIndex: plate.zIndex,
      pointerEvents: plate.pointerEvents,
      backgroundImage: plate.backgroundImage,
      backgroundSize: plate.backgroundSize,
      backgroundPosition: plate.backgroundPosition,
      backgroundRepeat: plate.backgroundRepeat,
      opacity: plate.opacity,
    },
    headerBg: style('header').backgroundColor,
    cardBg: style('card').backgroundColor,
    dockBg: style('dock').backgroundColor,
    assistantBg: style('assistant-bubble').backgroundColor,
    userBg: style('user-bubble').backgroundColor,
    assistantText: style('assistant-text').color,
    userText: style('user-text').color,
    userRole: { display: style('user-role').display, background: style('user-role').backgroundColor, color: style('user-role').color, box: box('user-role') },
    assistantRole: { display: style('assistant-role').display, background: style('assistant-role').backgroundColor, color: style('assistant-role').color, statusColor: style('assistant-status').color },
    actionBg: style('user-action').backgroundColor,
    actionColor: style('user-action').color,
    summaryBg: style('turn-summary').backgroundColor,
    summaryColor: style('turn-summary').color,
    hintBg: style('default-hint').backgroundColor,
    taskBg: style('task-note').backgroundColor,
    systemBg: style('system-note').backgroundColor,
    noticeBg: style('notice').backgroundColor,
    loadEarlierBg: style('load-earlier').backgroundColor,
    settings: {
      setting: box('chat-bg-setting'),
      preview: box('chat-bg-preview'),
      choose: box('chat-bg-choose'),
      remove: box('chat-bg-remove'),
      imageSlider: box('chat-bg-image-slider'),
      messageSlider: box('chat-bg-message-slider'),
      previewImage: { backgroundImage: style('chat-bg-preview-image').backgroundImage, backgroundSize: style('chat-bg-preview-image').backgroundSize },
      previewBubble: { background: style('chat-bg-preview-bubble').backgroundColor, box: box('chat-bg-preview-bubble') },
      emptyDisplay: getComputedStyle(document.querySelector('.chat-bg-preview-empty')).display,
    },
    menu: (() => {
      const m = document.getElementById('chat-bg-menu');
      const s = getComputedStyle(m);
      const item = document.getElementById('chat-bg-menu-choose');
      const i = getComputedStyle(item);
      const ic = getComputedStyle(document.getElementById('chat-bg-menu-icon'));
      return {
        position: s.position,
        zIndex: s.zIndex,
        background: s.backgroundColor,
        radius: s.borderTopLeftRadius,
        padding: s.padding,
        shadow: s.boxShadow,
        minWidth: s.minWidth,
        width: m.getBoundingClientRect().width,
        height: m.getBoundingClientRect().height,
        item: { display: i.display, alignItems: i.alignItems, gap: i.columnGap, fontSize: i.fontSize, padding: i.padding, cursor: i.cursor, whiteSpace: i.whiteSpace, height: item.getBoundingClientRect().height },
        icon: { width: ic.width, height: ic.height, color: ic.color },
        removeText: document.getElementById('chat-bg-menu-remove').textContent,
      };
    })(),
  };
})()`;

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 1260, height: 700, useContentSize: true });
  const timeout = setTimeout(() => {
    console.error('chat background smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;
  const js = (code) => win.webContents.executeJavaScript(code);
  const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
  await sleep(80);

  const initial = await js(measure);
  assert.equal(initial.sheet, true, 'stylesheet rules are readable');
  assert.equal(initial.sessionView.position, 'relative', 'the conversation frame anchors the background plate');
  assert.equal(initial.sessionView.isolation, 'isolate', 'the conversation frame forms its own stacking context');
  assert.equal(initial.sessionView.bg, 'rgba(0, 0, 0, 0)', 'the conversation frame itself stays transparent');
  assert.ok(initial.sessionView.top >= initial.header.bottom - 1, `conversation frame starts below the header (${initial.sessionView.top} vs ${initial.header.bottom})`);
  assert.ok(initial.sessionView.top - initial.header.bottom <= 1, 'conversation frame meets the header edge — the plate never sits behind it');
  assert.ok(initial.sessionView.top > initial.chatMain.top, 'conversation frame excludes the header band of chat-main');
  assert.ok(Math.abs((initial.sessionView.top + initial.sessionView.height) - initial.composer.top) <= 1, `conversation frame ends where the composer begins (${initial.sessionView.top + initial.sessionView.height} vs ${initial.composer.top})`);
  assert.ok(initial.composer.top > initial.chatMain.top, 'composer sits below the plate frame');
  assert.ok(initial.composer.bottom <= initial.chatMain.top + initial.chatMain.height + 1, 'composer belongs to chat-main below the conversation frame');
  assert.ok(initial.sessionView.height < initial.chatMain.height, `plate is smaller than the whole chat pane (${initial.sessionView.height} vs ${initial.chatMain.height})`);
  assert.equal(initial.plate.content, '""');
  assert.equal(initial.plate.position, 'absolute');
  assert.equal(initial.plate.top, '0px');
  assert.equal(initial.plate.left, '0px');
  assert.ok(Math.abs(parseFloat(initial.plate.width) - initial.sessionView.width) <= 1, `plate spans the conversation frame width (${initial.plate.width} vs ${initial.sessionView.width})`);
  assert.ok(Math.abs(parseFloat(initial.plate.height) - initial.sessionView.height) <= 1, `plate spans the conversation frame height (${initial.plate.height} vs ${initial.sessionView.height})`);
  assert.equal(initial.plate.zIndex, '-1', 'plate paints behind chat content');
  assert.equal(initial.plate.pointerEvents, 'none', 'plate never steals clicks');
  assert.equal(initial.plate.backgroundSize, 'contain', 'contain shows the whole image inside the conversation frame');
  assert.equal(initial.plate.backgroundPosition, '50% 50%');
  assert.equal(initial.plate.backgroundRepeat, 'no-repeat');
  assert.equal(initial.plate.backgroundImage, 'none', 'no image configured by default');
  assert.equal(initial.rootVars.bgOpacity, '0.6', 'default image opacity is 60%');
  assert.equal(initial.rootVars.msgOpacity, '0.8', 'default message opacity is 80%');
  assert.equal(initial.plate.opacity, '0.6', 'plate uses the default image opacity');
  assert.notEqual(initial.headerBg, 'rgba(0, 0, 0, 0)', 'header stays opaque over the image');
  assert.notEqual(initial.cardBg, 'rgba(0, 0, 0, 0)', 'composer card stays opaque');
  assert.notEqual(initial.dockBg, 'rgba(0, 0, 0, 0)', 'right dock keeps its own surface');
  assert.equal(initial.htmlClass, '', 'no background class without an image');
  assert.deepEqual(parseColor(initial.assistantBg), { r: 21, g: 26, b: 34, a: 1 }, 'assistant bubble is solid rgb(21, 26, 34) without a background image');
  assert.deepEqual(parseColor(initial.userBg), { r: 228, g: 231, b: 235, a: 1 }, 'user bubble is solid rgb(228, 231, 235) without a background image');
  assert.equal(initial.userRole.display, 'block', 'role line keeps its plain block look without an image');
  assert.equal(initial.userRole.background, 'rgba(0, 0, 0, 0)', 'no plaque on the role line without an image');
  assert.equal(initial.userRole.color, 'rgb(91, 102, 117)', 'role line keeps its faint tone without an image');
  assert.equal(initial.actionBg, 'rgba(0, 0, 0, 0)', 'copy action has no plaque without an image');
  assert.equal(initial.summaryBg, 'rgba(0, 0, 0, 0)', 'turn summary has no plaque without an image');
  assert.equal(initial.hintBg, 'rgba(0, 0, 0, 0)', 'default hint has no plaque without an image');
  assert.equal(initial.taskBg, 'rgba(0, 0, 0, 0)', 'task note has no plaque without an image');
  assert.equal(initial.systemBg, 'rgba(0, 0, 0, 0)', 'system note has no plaque without an image');
  assert.equal(initial.noticeBg, 'rgba(0, 0, 0, 0)', 'notice has no plaque without an image');
  assert.equal(initial.settings.emptyDisplay, 'none', 'preview hides its placeholder when an image is set');
  assert.equal(initial.settings.preview.width, 148, 'settings preview is 148px wide');
  assert.equal(initial.settings.preview.height, 86, 'settings preview is 86px tall');
  assert.ok(initial.settings.choose.width > 0 && initial.settings.remove.left > initial.settings.choose.left, 'settings image buttons sit side by side');
  assert.equal(initial.settings.imageSlider.width, initial.settings.messageSlider.width, 'both opacity sliders share one width');
  assert.equal(initial.settings.imageSlider.left, initial.settings.messageSlider.left, 'both opacity sliders start on the same x');
  assert.ok(initial.settings.imageSlider.width >= 120, `settings opacity sliders have usable width (${initial.settings.imageSlider.width}px)`);
  assert.ok(initial.settings.messageSlider.top > initial.settings.imageSlider.top, 'message opacity sits under image opacity');
  assert.ok(initial.settings.previewBubble.box.left > initial.settings.preview.left && initial.settings.previewBubble.box.width > 60, 'preview shows a sample message bubble over the image');
  assert.equal(initial.menu.position, 'fixed', 'background context menu floats at the pointer');
  assert.equal(initial.menu.zIndex, '60', 'background context menu shares the popup menu layer');
  assert.notEqual(initial.menu.background, 'rgba(0, 0, 0, 0)', 'background context menu has an opaque panel');
  assert.equal(initial.menu.radius, '10px');
  assert.equal(initial.menu.padding, '5px');
  assert.notEqual(initial.menu.shadow, 'none');
  assert.equal(initial.menu.minWidth, '200px');
  assert.ok(initial.menu.width >= 200, `background context menu is wide enough for the labels (${initial.menu.width}px)`);
  assert.equal(initial.menu.item.display, 'flex');
  assert.equal(initial.menu.item.alignItems, 'center');
  assert.equal(initial.menu.item.gap, '8px');
  assert.equal(initial.menu.item.fontSize, '12.5px');
  assert.equal(initial.menu.item.cursor, 'pointer');
  assert.equal(initial.menu.item.whiteSpace, 'nowrap');
  assert.equal(initial.menu.icon.width, '13px');
  assert.equal(initial.menu.icon.height, '13px');
  assert.equal(initial.menu.removeText, 'Remove background image');

  const image = 'url("coreai-bg://chat/chat-background-1.png")';
  await js(`(() => {
    const root = document.documentElement;
    root.classList.add('chat-bg-on');
    root.style.setProperty('--chat-bg-image', '${image}');
    root.style.setProperty('--chat-bg-opacity', '0.6');
    root.style.setProperty('--chat-msg-opacity', '0.8');
    document.getElementById('chat-bg-preview-image').style.backgroundImage = '${image}';
  })()`);
  await sleep(50);
  const configured = await js(measure);
  assert.equal(configured.htmlClass, 'chat-bg-on');
  assert.equal(configured.plate.backgroundImage, image, 'session-view::before uses the configured image');
  assert.equal(configured.plate.opacity, '0.6', 'image opacity variable drives the image plate only');
  assert.equal(configured.headerBg, initial.headerBg, 'header surface does not change with the image');
  assert.equal(configured.cardBg, initial.cardBg, 'composer card surface does not change with the image');
  assert.equal(configured.dockBg, initial.dockBg, 'right dock surface does not change with the image');
  assert.equal(configured.settings.previewImage.backgroundImage, image, 'settings preview shows the image');
  assert.equal(configured.settings.previewImage.backgroundSize, 'cover');
  assertRgba(configured.assistantBg, [21, 26, 34], 0.8, 'assistant bubble follows message opacity');
  assertRgba(configured.userBg, [228, 231, 235], 0.8, 'user bubble follows message opacity');
  assertRgba(configured.settings.previewBubble.background, [21, 26, 34], 0.8, 'settings preview bubble follows message opacity');
  assert.equal(configured.assistantText, 'rgb(219, 226, 234)', 'assistant text stays fully opaque');
  assert.equal(configured.userText, 'rgb(23, 26, 31)', 'user text stays fully opaque');
  assert.equal(configured.userRole.display, 'inline-flex', 'role line becomes a pill over the image');
  assertRgba(configured.userRole.background, [21, 26, 34], 0.78, 'role line plaque uses the surface tone');
  assert.equal(configured.userRole.color, 'rgb(138, 148, 163)', 'role line brightens to the muted tone over the image');
  assert.equal(configured.assistantRole.display, 'inline-flex', 'assistant role line becomes a pill too');
  assertRgba(configured.assistantRole.background, [21, 26, 34], 0.78, 'assistant role plaque');
  assert.equal(configured.assistantRole.statusColor, 'rgb(138, 148, 163)', 'running status stays readable over the image');
  assertRgba(configured.actionBg, [21, 26, 34], 0.78, 'copy action gets a plaque');
  assert.equal(configured.actionColor, 'rgb(138, 148, 163)', 'copy action stays muted on its plaque');
  assertRgba(configured.summaryBg, [21, 26, 34], 0.78, 'turn summary gets a plaque');
  assert.equal(configured.summaryColor, 'rgb(138, 148, 163)', 'turn summary brightens to the muted tone');
  assertRgba(configured.hintBg, [21, 26, 34], 0.78, 'default hint gets a plaque');
  assertRgba(configured.taskBg, [21, 26, 34], 0.78, 'task note gets a plaque');
  assertRgba(configured.systemBg, [21, 26, 34], 0.78, 'system note gets a plaque');
  assertRgba(configured.noticeBg, [21, 26, 34], 0.78, 'notice gets a plaque');
  assertRgba(configured.loadEarlierBg, [21, 26, 34], 0.78, 'load earlier button gets a plaque');
  assert.ok(near(configured.userRole.box.height, 22, 1.5), `role pill keeps a compact height (${configured.userRole.box.height}px)`);

  await js(`document.documentElement.style.setProperty('--chat-msg-opacity', '0.35')`);
  await sleep(30);
  const lighter = await js(measure);
  assertRgba(lighter.assistantBg, [21, 26, 34], 0.35, 'message opacity slider value drives the assistant bubble');
  assertRgba(lighter.userBg, [228, 231, 235], 0.35, 'message opacity slider value drives the user bubble');
  assertRgba(lighter.userRole.background, [21, 26, 34], 0.78, 'meta plaques do not fade with message opacity');
  assertRgba(lighter.summaryBg, [21, 26, 34], 0.78, 'turn summary plaque does not fade with message opacity');
  assert.equal(lighter.assistantText, 'rgb(219, 226, 234)', 'text stays opaque at any message opacity');

  await js(`document.documentElement.style.setProperty('--chat-msg-opacity', '0')`);
  await sleep(30);
  const invisible = await js(measure);
  assertRgba(invisible.assistantBg, [21, 26, 34], 0, 'message opacity 0 lets the image show through completely');
  assert.equal(invisible.assistantText, 'rgb(219, 226, 234)', 'message text stays opaque even at 0% bubble opacity');

  await js(`document.documentElement.classList.remove('chat-bg-on')`);
  await sleep(30);
  const removed = await js(measure);
  assert.deepEqual(parseColor(removed.assistantBg), { r: 21, g: 26, b: 34, a: 1 }, 'removing the image restores the solid assistant bubble');
  assert.deepEqual(parseColor(removed.userBg), { r: 228, g: 231, b: 235, a: 1 }, 'removing the image restores the solid user bubble');
  assert.equal(removed.userRole.display, 'block', 'removing the image restores the plain role line');

  win.destroy();
  console.log('chat background smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

// Electron smoke for the chat background layer: the .chat-main::before image plate stays behind
// the opaque chrome (header, bubbles, composer card), follows the CSS variables, and leaves the
// right dock untouched. Run with:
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
        <div class="session-stack"><div class="session-view">
          <div class="transcript" id="transcript">
            <div class="msg user" id="user-msg"><div class="role">USER</div><div class="bubble" id="user-bubble"><div class="msg-text">Hello there</div></div></div>
            <div class="msg assistant" id="assistant-msg"><div class="role">ASSISTANT</div><div class="bubble md" id="assistant-bubble"><div class="md-body"><p>A reply over the background.</p></div></div></div>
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
        <input id="chat-bg-slider" type="range" min="0" max="100" value="35">
        <span class="chat-bg-opacity-value" id="chat-bg-value">35%</span>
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

const measure = `(() => {
  const chatMain = document.getElementById('chat-main');
  const plate = getComputedStyle(chatMain, '::before');
  const rect = chatMain.getBoundingClientRect();
  const style = (id) => getComputedStyle(document.getElementById(id));
  const box = (id) => {
    const r = document.getElementById(id).getBoundingClientRect();
    return { left: r.left, top: r.top, width: r.width, height: r.height };
  };
  return {
    sheet: [...document.styleSheets].some((s) => { try { return [...s.cssRules].some((r) => r.selectorText === '.chat-main::before'); } catch { return false; } }),
    chatMain: { width: rect.width, height: rect.height, position: getComputedStyle(chatMain).position, isolation: getComputedStyle(chatMain).isolation, bg: getComputedStyle(chatMain).backgroundColor },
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
    userBg: style('user-bubble').backgroundColor,
    assistantBg: style('assistant-bubble').backgroundColor,
    cardBg: style('card').backgroundColor,
    dockBg: style('dock').backgroundColor,
    chatBgVar: style('chat-main').getPropertyValue('--chat-bg-image').trim(),
    settings: {
      setting: box('chat-bg-setting'),
      preview: box('chat-bg-preview'),
      choose: box('chat-bg-choose'),
      remove: box('chat-bg-remove'),
      slider: box('chat-bg-slider'),
      previewImage: { backgroundImage: style('chat-bg-preview-image').backgroundImage, backgroundSize: style('chat-bg-preview-image').backgroundSize },
      emptyDisplay: style('chat-bg-preview-image') && getComputedStyle(document.querySelector('.chat-bg-preview-empty')).display,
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
  assert.equal(initial.chatMain.position, 'relative', 'chat-main anchors the background plate');
  assert.equal(initial.chatMain.isolation, 'isolate', 'chat-main forms its own stacking context');
  assert.equal(initial.chatMain.bg, 'rgba(0, 0, 0, 0)', 'chat-main itself stays transparent');
  assert.equal(initial.plate.content, '""');
  assert.equal(initial.plate.position, 'absolute');
  assert.equal(initial.plate.top, '0px');
  assert.equal(initial.plate.left, '0px');
  assert.ok(Math.abs(parseFloat(initial.plate.width) - initial.chatMain.width) <= 1, `plate spans chat-main width (${initial.plate.width} vs ${initial.chatMain.width})`);
  assert.ok(Math.abs(parseFloat(initial.plate.height) - initial.chatMain.height) <= 1, `plate spans chat-main height (${initial.plate.height} vs ${initial.chatMain.height})`);
  assert.equal(initial.plate.zIndex, '-1', 'plate paints behind chat content');
  assert.equal(initial.plate.pointerEvents, 'none', 'plate never steals clicks');
  assert.equal(initial.plate.backgroundSize, 'cover');
  assert.equal(initial.plate.backgroundPosition, '50% 50%');
  assert.equal(initial.plate.backgroundRepeat, 'no-repeat');
  assert.equal(initial.plate.backgroundImage, 'none', 'no image configured by default');
  assert.equal(initial.plate.opacity, '0.25', 'default opacity is 25%');
  assert.notEqual(initial.headerBg, 'rgba(0, 0, 0, 0)', 'header stays opaque over the image');
  assert.notEqual(initial.assistantBg, 'rgba(0, 0, 0, 0)', 'assistant bubble stays opaque');
  assert.notEqual(initial.userBg, 'rgba(0, 0, 0, 0)', 'user bubble stays opaque');
  assert.notEqual(initial.cardBg, 'rgba(0, 0, 0, 0)', 'composer card stays opaque');
  assert.notEqual(initial.dockBg, 'rgba(0, 0, 0, 0)', 'right dock keeps its own surface');
  assert.equal(initial.settings.emptyDisplay, 'none', 'preview hides its placeholder when an image is set');
  assert.equal(initial.settings.preview.width, 148, 'settings preview is 148px wide');
  assert.equal(initial.settings.preview.height, 86, 'settings preview is 86px tall');
  assert.ok(initial.settings.choose.width > 0 && initial.settings.remove.left > initial.settings.choose.left, 'settings image buttons sit side by side');
  assert.ok(initial.settings.slider.width >= 120, `settings opacity slider has usable width (${initial.settings.slider.width}px)`);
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
    root.style.setProperty('--chat-bg-image', '${image}');
    root.style.setProperty('--chat-bg-opacity', '0.4');
    document.getElementById('chat-bg-preview-image').style.backgroundImage = '${image}';
  })()`);
  await sleep(50);
  const configured = await js(measure);
  assert.equal(configured.plate.backgroundImage, image, 'chat-main::before uses the configured image');
  assert.equal(configured.plate.opacity, '0.4', 'opacity variable drives the image plate only');
  assert.equal(configured.headerBg, initial.headerBg, 'header surface does not change with the image');
  assert.equal(configured.assistantBg, initial.assistantBg, 'assistant bubble surface does not change with the image');
  assert.equal(configured.userBg, initial.userBg, 'user bubble surface does not change with the image');
  assert.equal(configured.cardBg, initial.cardBg, 'composer card surface does not change with the image');
  assert.equal(configured.dockBg, initial.dockBg, 'right dock surface does not change with the image');
  assert.equal(configured.settings.previewImage.backgroundImage, image, 'settings preview shows the image');
  assert.equal(configured.settings.previewImage.backgroundSize, 'cover');

  await js(`document.documentElement.style.setProperty('--chat-bg-opacity', '0')`);
  await sleep(30);
  const hidden = await js(measure);
  assert.equal(hidden.plate.opacity, '0', 'opacity 0 fades the image plate out');

  win.destroy();
  console.log('chat background smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

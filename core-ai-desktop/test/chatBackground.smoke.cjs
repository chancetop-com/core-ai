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
              <div class="msg-actions" id="assistant-actions"><div class="turn-summary" id="turn-summary">✦ 13s | Waiting · 4s | 120,344 tokens</div><button class="msg-action" id="assistant-action" type="button">Copy</button></div>
            </div>
            <div class="plan-block" id="plan-block">
              <div class="plan-head"><span class="plan-title">Plan</span><span class="plan-count">1/2</span></div>
              <div class="plan-item done"><span class="plan-mark">✓</span><span class="plan-text">First step</span></div>
              <div class="plan-item active"><span class="plan-mark">▸</span><span class="plan-text">Second step</span></div>
            </div>
            <div class="rich-card" id="rich-card"><div class="rich-card-title">Card</div></div>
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
  const plate = getComputedStyle(chatMain, '::before');
  const backdrop = getComputedStyle(chatMain, '::after');
  const mainRect = chatMain.getBoundingClientRect();
  const viewRect = sessionView.getBoundingClientRect();
  const headerRect = document.getElementById('header').getBoundingClientRect();
  const composerRect = document.getElementById('composer').getBoundingClientRect();
  const style = (id) => getComputedStyle(document.getElementById(id));
  const box = (id) => {
    const r = document.getElementById(id).getBoundingClientRect();
    return { left: r.left, top: r.top, right: r.right, bottom: r.bottom, width: r.width, height: r.height };
  };
  const rootStyle = getComputedStyle(document.documentElement);
  return {
    sheet: [...document.styleSheets].some((s) => { try { return [...s.cssRules].some((r) => typeof r.selectorText === 'string' && r.selectorText.includes('.chat-main::before') && r.selectorText.includes('.chat-main::after')); } catch { return false; } }),
    htmlClass: document.documentElement.className,
    rootVars: {
      bgImage: rootStyle.getPropertyValue('--chat-bg-image').trim(),
      bgOpacity: rootStyle.getPropertyValue('--chat-bg-opacity').trim(),
      msgOpacity: rootStyle.getPropertyValue('--chat-msg-opacity').trim(),
    },
    chatMain: { left: mainRect.left, top: mainRect.top, width: mainRect.width, height: mainRect.height, position: getComputedStyle(chatMain).position, isolation: getComputedStyle(chatMain).isolation, bg: getComputedStyle(chatMain).backgroundColor },
    header: { top: headerRect.top, bottom: headerRect.bottom, height: headerRect.height },
    composer: { top: composerRect.top, bottom: composerRect.bottom, height: composerRect.height },
    sessionView: { left: viewRect.left, top: viewRect.top, bottom: viewRect.bottom, width: viewRect.width, height: viewRect.height, position: getComputedStyle(sessionView).position, bg: getComputedStyle(sessionView).backgroundColor, beforeContent: getComputedStyle(sessionView, '::before').content },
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
    backdrop: {
      content: backdrop.content,
      position: backdrop.position,
      top: backdrop.top,
      left: backdrop.left,
      width: backdrop.width,
      height: backdrop.height,
      zIndex: backdrop.zIndex,
      pointerEvents: backdrop.pointerEvents,
      backgroundImage: backdrop.backgroundImage,
      backgroundSize: backdrop.backgroundSize,
      backgroundPosition: backdrop.backgroundPosition,
      backgroundRepeat: backdrop.backgroundRepeat,
      filter: backdrop.filter,
      clipPath: backdrop.clipPath,
    },
    headerBg: style('header').backgroundColor,
    cardBg: style('card').backgroundColor,
    dockBg: style('dock').backgroundColor,
    assistantBg: style('assistant-bubble').backgroundColor,
    userBg: style('user-bubble').backgroundColor,
    assistantText: style('assistant-text').color,
    userText: style('user-text').color,
    userRole: { display: style('user-role').display, background: style('user-role').backgroundColor, color: style('user-role').color, box: box('user-role'), marginLeft: style('user-role').marginLeft },
    assistantRole: { display: style('assistant-role').display, background: style('assistant-role').backgroundColor, color: style('assistant-role').color, statusColor: style('assistant-status').color, box: box('assistant-role') },
    userBubble: box('user-bubble'),
    assistantBubble: box('assistant-bubble'),
    planBlock: {
      bg: style('plan-block').backgroundColor,
      radius: [style('plan-block').borderTopLeftRadius, style('plan-block').borderTopRightRadius, style('plan-block').borderBottomRightRadius, style('plan-block').borderBottomLeftRadius],
      padding: style('plan-block').padding,
      box: box('plan-block'),
    },
    richCard: {
      bg: style('rich-card').backgroundColor,
      radius: [style('rich-card').borderTopLeftRadius, style('rich-card').borderTopRightRadius, style('rich-card').borderBottomRightRadius, style('rich-card').borderBottomLeftRadius],
      box: box('rich-card'),
    },
    actionBg: style('user-action').backgroundColor,
    actionColor: style('user-action').color,
    summaryBg: style('turn-summary').backgroundColor,
    summaryColor: style('turn-summary').color,
    summary: {
      box: box('turn-summary'),
      parentClass: document.getElementById('turn-summary').parentElement.className,
      parentId: document.getElementById('turn-summary').parentElement.id,
      margin: style('turn-summary').margin,
      fontSize: style('turn-summary').fontSize,
      standalone: document.getElementById('turn-summary').parentElement.id !== 'assistant-actions',
    },
    assistantAction: { box: box('assistant-action'), bg: style('assistant-action').backgroundColor, color: style('assistant-action').color },
    transcriptChildren: [...document.getElementById('transcript').children].map((el) => el.className),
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
  assert.equal(initial.chatMain.position, 'relative', 'chat-main anchors the background plate');
  assert.equal(initial.chatMain.isolation, 'isolate', 'chat-main forms its own stacking context');
  assert.equal(initial.chatMain.bg, 'rgba(0, 0, 0, 0)', 'chat-main itself stays transparent');
  assert.equal(initial.sessionView.beforeContent, 'none', 'the conversation frame no longer carries a plate of its own');
  assert.equal(initial.sessionView.position, 'static', 'session-view is a plain flex column again');
  assert.equal(initial.sessionView.bg, 'rgba(0, 0, 0, 0)', 'the conversation frame stays transparent');
  assert.ok(near(initial.sessionView.top, initial.header.bottom), `transcript starts right under the header (${initial.sessionView.top} vs ${initial.header.bottom})`);
  assert.ok(near(initial.sessionView.bottom, initial.composer.top), `transcript ends where the composer begins (${initial.sessionView.bottom} vs ${initial.composer.top})`);
  assert.equal(initial.plate.content, 'none', 'no plate is painted without a background image');
  assert.equal(initial.backdrop.content, 'none', 'no ambient backdrop is painted without a background image');
  assert.equal(initial.rootVars.bgOpacity, '0.6', 'default image opacity is 60%');
  assert.equal(initial.rootVars.msgOpacity, '0.8', 'default message opacity is 80%');
  assert.notEqual(initial.headerBg, 'rgba(0, 0, 0, 0)', 'header stays opaque over the image');
  assert.notEqual(initial.cardBg, 'rgba(0, 0, 0, 0)', 'composer card stays opaque');
  assert.notEqual(initial.dockBg, 'rgba(0, 0, 0, 0)', 'right dock keeps its own surface');
  assert.equal(initial.htmlClass, '', 'no background class without an image');
  assert.deepEqual(parseColor(initial.assistantBg), { r: 21, g: 26, b: 34, a: 1 }, 'assistant bubble is solid rgb(21, 26, 34) without a background image');
  assert.deepEqual(parseColor(initial.userBg), { r: 228, g: 231, b: 235, a: 1 }, 'user bubble is solid rgb(228, 231, 235) without a background image');
  assert.deepEqual(parseColor(initial.planBlock.bg), { r: 21, g: 26, b: 34, a: 1 }, 'plan card is solid rgb(21, 26, 34) without a background image');
  assert.deepEqual(parseColor(initial.richCard.bg), { r: 21, g: 26, b: 34, a: 1 }, 'rich card is solid rgb(21, 26, 34) without a background image');
  assert.deepEqual(initial.planBlock.radius, ['4px', '14px', '14px', '14px'], 'plan card carries the assistant bubble tail radius');
  assert.deepEqual(initial.richCard.radius, ['4px', '14px', '14px', '14px'], 'rich card carries the assistant bubble tail radius');
  assert.equal(initial.planBlock.padding, '10px 14px', 'plan card shares the assistant bubble padding');
  assert.ok(near(initial.planBlock.box.width, initial.assistantBubble.width), `plan card matches the assistant bubble width (${initial.planBlock.box.width} vs ${initial.assistantBubble.width})`);
  assert.ok(near(initial.planBlock.box.left, initial.assistantBubble.left), `plan card aligns with the assistant bubble left edge (${initial.planBlock.box.left} vs ${initial.assistantBubble.left})`);
  assert.ok(near(initial.richCard.box.width, initial.assistantBubble.width), `rich card matches the assistant bubble width (${initial.richCard.box.width} vs ${initial.assistantBubble.width})`);
  assert.equal(initial.userRole.display, 'block', 'role line keeps its plain block look without an image');
  assert.equal(initial.userRole.background, 'rgba(0, 0, 0, 0)', 'no plaque on the role line without an image');
  assert.equal(initial.userRole.color, 'rgb(91, 102, 117)', 'role line keeps its faint tone without an image');
  assert.equal(initial.summary.parentClass, 'msg-actions', 'turn summary lives in the message action row');
  assert.equal(initial.summary.parentId, 'assistant-actions', 'turn summary shares the Copy row');
  assert.equal(initial.summary.margin, '0px', 'in-row summary drops its standalone top margin');
  assert.ok(near(initial.summary.box.top + initial.summary.box.height / 2, initial.assistantAction.box.top + initial.assistantAction.box.height / 2, 2), 'turn summary and Copy sit on one line');
  assert.ok(initial.summary.box.left < initial.assistantAction.box.left, 'turn summary sits to the left of Copy');
  assert.ok(initial.summary.box.right <= initial.assistantAction.box.left + 0.5, 'turn summary and Copy do not overlap');
  assert.ok(!initial.transcriptChildren.some((cls) => cls.includes('turn-summary')), 'no separate turn-summary line in the transcript');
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
  assert.equal(configured.plate.content, '""', 'sharp plate paints once an image is set');
  assert.equal(configured.plate.position, 'absolute');
  assert.equal(configured.plate.top, '40px', 'plate starts below the 40px header');
  assert.equal(configured.plate.left, '0px');
  assert.ok(near(parseFloat(configured.plate.width), configured.chatMain.width), `plate spans the chat pane width (${configured.plate.width} vs ${configured.chatMain.width})`);
  assert.ok(near(parseFloat(configured.plate.height), configured.chatMain.height - 40), `plate spans from the header bottom to the bottom edge (${configured.plate.height} vs ${configured.chatMain.height - 40})`);
  assert.ok(near(parseFloat(configured.plate.top) + parseFloat(configured.plate.height), configured.chatMain.top + configured.chatMain.height), 'plate bottom is flush with the chat pane bottom');
  assert.ok(configured.composer.top > configured.chatMain.top + 40 && configured.composer.bottom <= configured.chatMain.top + configured.chatMain.height + 1, 'the composer sits inside the plate region');
  assert.ok(near(parseFloat(configured.plate.top) + parseFloat(configured.plate.height), configured.composer.bottom), 'the plate reaches down past the composer to the pane bottom');
  assert.equal(configured.plate.zIndex, '-1', 'plate paints behind chat content');
  assert.equal(configured.plate.pointerEvents, 'none', 'plate never steals clicks');
  assert.equal(configured.plate.backgroundSize, '100% 100%, contain', 'contain shows the whole image inside the pane below the header');
  assert.ok(configured.plate.backgroundPosition.split(',').every((v) => v.trim() === '50% 50%'), `both plate layers are centred (${configured.plate.backgroundPosition})`);
  assert.ok(configured.plate.backgroundRepeat.split(',').every((v) => v.trim() === 'no-repeat'), `both plate layers do not repeat (${configured.plate.backgroundRepeat})`);
  assert.ok(configured.plate.backgroundImage.startsWith('linear-gradient('), `plate carries the dimming veil (${configured.plate.backgroundImage.slice(0, 80)})`);
  assert.ok(configured.plate.backgroundImage.includes(image), 'plate uses the configured image');
  assert.ok(configured.plate.backgroundImage.includes('/ 0.4)'), `veil is pane colour at 1 - 0.6 opacity (${configured.plate.backgroundImage.slice(0, 110)})`);
  assert.equal(configured.plate.opacity, '1', 'plate is opaque; the veil does the dimming');
  assert.equal(configured.backdrop.content, '""', 'ambient backdrop paints behind the sharp plate');
  assert.equal(configured.backdrop.position, 'absolute');
  assert.equal(configured.backdrop.zIndex, '-2', 'backdrop paints behind the sharp plate');
  assert.equal(configured.backdrop.pointerEvents, 'none', 'backdrop never steals clicks');
  assert.equal(configured.backdrop.top, '-40px', 'backdrop box starts 80px above the header bottom (inset -80px, top 40 - 80)');
  assert.equal(configured.backdrop.left, '-80px', 'backdrop box bleeds 80px left of the pane');
  assert.ok(near(parseFloat(configured.backdrop.width), configured.chatMain.width + 160), `backdrop box is 80px larger on each side (${configured.backdrop.width} vs ${configured.chatMain.width + 160})`);
  assert.ok(near(parseFloat(configured.backdrop.height), configured.chatMain.height - 40 + 160), `backdrop box is 80px larger top and bottom (${configured.backdrop.height} vs ${configured.chatMain.height - 40 + 160})`);
  assert.equal(configured.backdrop.backgroundSize, '100% 100%, cover', 'backdrop scales the image to cover the pane');
  assert.ok(configured.backdrop.backgroundPosition.split(',').every((v) => v.trim() === '50% 50%'), `backdrop is centred (${configured.backdrop.backgroundPosition})`);
  assert.ok(configured.backdrop.backgroundRepeat.split(',').every((v) => v.trim() === 'no-repeat'), `backdrop does not repeat (${configured.backdrop.backgroundRepeat})`);
  assert.equal(configured.backdrop.filter, 'blur(24px)', 'backdrop is blurred so it reads as ambient colour');
  assert.equal(configured.backdrop.clipPath, 'inset(80px)', 'backdrop is clipped back to the pane rect, no bleed over sidebar or dock');
  assert.ok(configured.backdrop.backgroundImage.startsWith('linear-gradient(') && configured.backdrop.backgroundImage.includes(image), 'backdrop carries the veil and the same image');
  assert.equal(configured.headerBg, initial.headerBg, 'header surface does not change with the image');
  assert.equal(configured.cardBg, initial.cardBg, 'composer card surface does not change with the image');
  assert.equal(configured.dockBg, initial.dockBg, 'right dock surface does not change with the image');
  assert.equal(configured.settings.previewImage.backgroundImage, image, 'settings preview shows the image');
  assert.equal(configured.settings.previewImage.backgroundSize, 'cover');
  assertRgba(configured.assistantBg, [21, 26, 34], 0.8, 'assistant bubble follows message opacity');
  assertRgba(configured.userBg, [228, 231, 235], 0.8, 'user bubble follows message opacity');
  assertRgba(configured.planBlock.bg, [21, 26, 34], 0.8, 'plan card follows message opacity like the assistant bubble');
  assertRgba(configured.richCard.bg, [21, 26, 34], 0.8, 'rich card follows message opacity like the assistant bubble');
  assert.ok(near(configured.planBlock.box.width, configured.assistantBubble.width), `plan card keeps the assistant bubble width over the image (${configured.planBlock.box.width} vs ${configured.assistantBubble.width})`);
  assert.ok(near(configured.planBlock.box.left, configured.assistantBubble.left), 'plan card keeps the assistant bubble left edge over the image');
  assert.ok(near(configured.richCard.box.width, configured.assistantBubble.width), `rich card keeps the assistant bubble width over the image (${configured.richCard.box.width} vs ${configured.assistantBubble.width})`);
  assertRgba(configured.settings.previewBubble.background, [21, 26, 34], 0.8, 'settings preview bubble follows message opacity');
  assert.equal(configured.assistantText, 'rgb(219, 226, 234)', 'assistant text stays fully opaque');
  assert.equal(configured.userText, 'rgb(23, 26, 31)', 'user text stays fully opaque');
  assert.equal(configured.userRole.display, 'flex', 'role line becomes a block-level pill over the image');
  assert.ok(parseFloat(configured.userRole.marginLeft) > 0, `user role pill is pushed to the right edge (margin-left ${configured.userRole.marginLeft})`);
  assertRgba(configured.userRole.background, [21, 26, 34], 0.78, 'role line plaque uses the surface tone');
  assert.equal(configured.userRole.color, 'rgb(138, 148, 163)', 'role line brightens to the muted tone over the image');
  assert.ok(configured.userRole.box.bottom <= configured.userBubble.top + 0.5, `user role pill stays on its own line above the bubble (${configured.userRole.box.bottom} vs ${configured.userBubble.top})`);
  assert.ok(near(configured.userRole.box.right, configured.userBubble.right), `user role pill aligns with the bubble right edge (${configured.userRole.box.right} vs ${configured.userBubble.right})`);
  assert.ok(configured.userRole.box.width < 160, `user role pill hugs its content instead of spanning the row (${configured.userRole.box.width}px)`);
  assert.equal(configured.assistantRole.display, 'flex', 'assistant role line becomes a block-level pill too');
  assertRgba(configured.assistantRole.background, [21, 26, 34], 0.78, 'assistant role plaque');
  assert.equal(configured.assistantRole.statusColor, 'rgb(138, 148, 163)', 'running status stays readable over the image');
  assert.ok(configured.assistantRole.box.bottom <= configured.assistantBubble.top + 0.5, `assistant role pill stays on its own line above the bubble (${configured.assistantRole.box.bottom} vs ${configured.assistantBubble.top})`);
  assert.ok(near(configured.assistantRole.box.left, configured.assistantBubble.left), 'assistant role pill starts at the bubble left edge');
  assert.ok(configured.assistantRole.box.right < configured.assistantBubble.right, 'assistant role pill is only as wide as its content');
  assert.equal(configured.summary.parentClass, 'msg-actions', 'summary stays in the action row with the image on');
  assert.ok(near(configured.summary.box.top + configured.summary.box.height / 2, configured.assistantAction.box.top + configured.assistantAction.box.height / 2, 2), 'plaque summary and plaque Copy stay on one line');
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
  assertRgba(lighter.planBlock.bg, [21, 26, 34], 0.35, 'message opacity slider value drives the plan card');
  assertRgba(lighter.richCard.bg, [21, 26, 34], 0.35, 'message opacity slider value drives the rich card');
  assertRgba(lighter.userRole.background, [21, 26, 34], 0.78, 'meta plaques do not fade with message opacity');
  assertRgba(lighter.summaryBg, [21, 26, 34], 0.78, 'turn summary plaque does not fade with message opacity');
  assert.equal(lighter.assistantText, 'rgb(219, 226, 234)', 'text stays opaque at any message opacity');

  await js(`document.documentElement.style.setProperty('--chat-msg-opacity', '0')`);
  await sleep(30);
  const invisible = await js(measure);
  assertRgba(invisible.assistantBg, [21, 26, 34], 0, 'message opacity 0 lets the image show through completely');
  assert.equal(invisible.assistantText, 'rgb(219, 226, 234)', 'message text stays opaque even at 0% bubble opacity');

  await js(`document.documentElement.style.setProperty('--chat-bg-opacity', '0')`);
  await sleep(30);
  const noImageOpacity = await js(measure);
  assert.ok(noImageOpacity.plate.backgroundImage.startsWith('linear-gradient(color(srgb 0.0588235 0.0666667 0.0823529), color(srgb 0.0588235 0.0666667 0.0823529))'), `opacity 0 turns the veil fully opaque — the picture disappears (${noImageOpacity.plate.backgroundImage.slice(0, 120)})`);
  assert.equal(noImageOpacity.plate.opacity, '1');
  assert.equal(noImageOpacity.backdrop.filter, 'blur(24px)', 'backdrop stays in place behind the opaque veil');

  await js(`document.documentElement.style.setProperty('--chat-bg-opacity', '1')`);
  await sleep(30);
  const fullImageOpacity = await js(measure);
  assert.ok(fullImageOpacity.plate.backgroundImage.startsWith('linear-gradient(color(srgb 0 0 0 / 0), color(srgb 0 0 0 / 0))'), `opacity 1 leaves no veil (${fullImageOpacity.plate.backgroundImage.slice(0, 80)})`);

  await js(`document.documentElement.classList.remove('chat-bg-on')`);
  await sleep(30);
  const removed = await js(measure);
  assert.equal(removed.plate.content, 'none', 'removing the image removes the plate');
  assert.equal(removed.backdrop.content, 'none', 'removing the image removes the backdrop');
  assert.deepEqual(parseColor(removed.assistantBg), { r: 21, g: 26, b: 34, a: 1 }, 'removing the image restores the solid assistant bubble');
  assert.deepEqual(parseColor(removed.userBg), { r: 228, g: 231, b: 235, a: 1 }, 'removing the image restores the solid user bubble');
  assert.deepEqual(parseColor(removed.planBlock.bg), { r: 21, g: 26, b: 34, a: 1 }, 'removing the image restores the solid plan card');
  assert.deepEqual(parseColor(removed.richCard.bg), { r: 21, g: 26, b: 34, a: 1 }, 'removing the image restores the solid rich card');
  assert.equal(removed.userRole.display, 'block', 'removing the image restores the plain role line');

  // Expanding the composer must not move or shrink the background plate: the plate lives on
  // chat-main and reaches the pane bottom, so the taller composer simply floats over it.
  await js(`(() => { const root = document.documentElement; root.classList.add('chat-bg-on'); root.style.setProperty('--chat-bg-opacity', '0.6'); document.getElementById('composer').style.height = '240px'; document.getElementById('composer').style.flex = 'none'; })()`);
  await sleep(60);
  const expanded = await js(measure);
  assert.ok(expanded.composer.top < configured.composer.top - 50, `composer expanded upward (${configured.composer.top} -> ${expanded.composer.top})`);
  assert.ok(expanded.composer.bottom <= configured.chatMain.top + configured.chatMain.height + 1, 'expanded composer still ends at the pane bottom');
  assert.equal(expanded.plate.top, configured.plate.top, 'expanding the composer does not move the plate top');
  assert.equal(expanded.plate.height, configured.plate.height, 'expanding the composer does not change the plate height');
  assert.equal(expanded.plate.width, configured.plate.width, 'expanding the composer does not change the plate width');
  assert.ok(near(parseFloat(expanded.plate.top) + parseFloat(expanded.plate.height), expanded.composer.bottom), 'the plate still covers the expanded composer down to the bottom');
  assert.ok(expanded.composer.top > parseFloat(expanded.plate.top), 'expanded composer stays inside the plate region');
  assert.ok(expanded.composer.top < expanded.sessionView.bottom + 1, 'transcript shrank while the composer grew');
  assert.equal(expanded.plate.backgroundSize, '100% 100%, contain', 'plate keeps contain while the composer expands');
  assert.equal(expanded.backdrop.top, configured.backdrop.top, 'expanding the composer does not move the ambient backdrop');
  assert.equal(expanded.backdrop.height, configured.backdrop.height, 'expanding the composer does not change the ambient backdrop height');

  // Dock open: the chat pane narrows to roughly half the window and gets taller than the 16:9
  // picture. The sharp plate must stay contained (whole picture, undistorted) while the blurred
  // backdrop keeps covering the whole pane, including the bands above and below the picture.
  await js(`(() => { document.getElementById('composer').style.height = ''; document.getElementById('composer').style.flex = ''; document.getElementById('dock').hidden = false; })()`);
  await sleep(120);
  const docked = await js(measure);
  assert.ok(docked.chatMain.width < configured.chatMain.width * 0.6, `dock narrowed the chat pane (${configured.chatMain.width} -> ${docked.chatMain.width})`);
  assert.ok(parseFloat(docked.plate.width) < parseFloat(configured.plate.width), 'sharp plate follows the narrowed pane');
  assert.equal(docked.plate.backgroundSize, '100% 100%, contain', 'sharp plate stays contained in the narrow pane');
  assert.equal(docked.plate.opacity, '1', 'sharp plate stays opaque (veil dims it)');
  assert.equal(docked.backdrop.backgroundSize, '100% 100%, cover', 'backdrop keeps covering the narrowed pane');
  assert.equal(docked.backdrop.filter, 'blur(24px)');
  assert.ok(near(parseFloat(docked.backdrop.width), docked.chatMain.width + 160), `backdrop box still bleeds 80px per side in the narrow pane (${docked.backdrop.width} vs ${docked.chatMain.width + 160})`);
  assert.ok(near(parseFloat(docked.backdrop.height), docked.chatMain.height - 40 + 160), `backdrop box still bleeds 80px top and bottom in the narrow pane (${docked.backdrop.height} vs ${docked.chatMain.height - 40 + 160})`);
  assert.equal(docked.backdrop.clipPath, 'inset(80px)', 'backdrop stays clipped to the pane rect so it never bleeds into the dock');
  assert.ok(docked.plate.backgroundImage.includes(image) && docked.backdrop.backgroundImage.includes(image), 'both layers keep the image when the dock opens');
  assert.equal(docked.plate.backgroundImage.includes('/ 0.4)'), true, 'veil still dims the sharp plate to 60%');

  win.destroy();
  console.log('chat background smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

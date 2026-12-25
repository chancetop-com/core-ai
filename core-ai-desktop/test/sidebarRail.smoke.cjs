// Electron smoke for the collapsible sidebar: loads the real styles.css against the sidebar DOM
// the renderer builds and verifies the 256px expanded sidebar (with top-pinned #sidebar-scope),
// true 0px collapse (visibility: hidden, zero focus/layout bleed) + floating top-left controls
// (including the compact Local/Cloud toggle), and clean restoration.
// Run with: ./node_modules/.bin/electron test/sidebarRail.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-sidebar-rail-'));
const page = path.join(dir, 'preview.html');
const fileUrl = (target) => `file:///${target.replace(/\\/g, '/')}`;

const ic = '<svg class="ic" viewBox="0 0 24 24"></svg>';

const html = `<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<link rel="stylesheet" href="${fileUrl(stylesheet)}">
</head><body>
<div id="app">
  <aside id="sidebar">
    <div class="brand">
      <img class="brand-logo brand-logo-dark" alt="core-ai" />
      <img class="brand-logo brand-logo-light" alt="core-ai" />
      <button class="sidebar-toggle" type="button">${ic}</button>
    </div>
    <div id="sidebar-scope">
      <div class="sessions-tabs segmented" id="scope-tabs">
        <button class="sessions-tab active" data-realm="local" type="button">Local</button>
        <button class="sessions-tab" data-realm="server" type="button">Cloud</button>
      </div>
      <button class="nav-item nav-item-new" id="scope-new-chat" type="button">${ic}<span class="nav-text">New chat</span><span class="nav-kbd">⌘N</span></button>
    </div>
    <nav id="nav">
      <div class="projects-tree" id="projects-tree">
        <div class="project-session-row"><button class="project-session-btn" type="button"><span class="project-session-title">A local session</span></button></div>
      </div>
    </nav>
    <div id="sidebar-footer">
      <button class="nav-item library-trigger" type="button">${ic}<span class="nav-text">Library</span></button>
      <div class="footer-account-bar">
        <button class="profile-row" type="button"><span class="avatar">X</span><span class="profile-box"><span class="profile-name">Xander</span></span></button>
        <button class="footer-settings-btn" type="button">${ic}</button>
      </div>
    </div>
  </aside>
  <div class="window-collapsed-controls" id="collapsed-controls">
    <button class="collapsed-ctrl-btn" type="button">${ic}</button>
    <button class="collapsed-ctrl-btn" type="button">${ic}</button>
    <div class="sessions-tabs segmented compact" id="compact-tabs">
      <button class="sessions-tab active" data-realm="local" type="button">${ic}</button>
      <button class="sessions-tab" data-realm="server" type="button">${ic}</button>
    </div>
  </div>
  <main id="main"><section id="content"><div class="chat-header"><span class="chat-title">New chat</span></div></section></main>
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
  const shown = (selector) => {
    const el = document.querySelector(selector);
    if (!el) return null;
    const style = getComputedStyle(el);
    const rect = el.getBoundingClientRect();
    return {
      display: style.display,
      visibility: style.visibility,
      width: rect.width,
      height: rect.height,
      top: rect.top,
      bottom: rect.bottom,
      left: rect.left,
      right: rect.right,
    };
  };
  return {
    sidebar: shown('#sidebar'),
    scopeTabs: shown('#scope-tabs'),
    scopeNewChat: shown('#scope-new-chat'),
    collapsedControls: shown('#collapsed-controls'),
    compactTabs: shown('#compact-tabs'),
    chatTitle: shown('.chat-title'),
  };
})()`;

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 1000, height: 700, useContentSize: true });
  const timeout = setTimeout(() => {
    console.error('sidebar rail smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;
  const js = (code) => win.webContents.executeJavaScript(code);

  const expanded = await js(measure);
  assert.equal(expanded.sidebar.width, 256, 'expanded sidebar is 256px wide');
  assert.notEqual(expanded.scopeTabs.display, 'none', 'expanded: top-level Local/Cloud switch is shown');
  assert.ok(expanded.scopeTabs.bottom <= expanded.scopeNewChat.top + 1, 'expanded: Local/Cloud switch sits above New chat');
  assert.equal(expanded.collapsedControls.visibility, 'hidden', 'expanded: floating collapsed controls are hidden');

  const waitForWidth = async (width) => {
    for (let i = 0; i < 60; i += 1) {
      if (Math.abs((await js(`document.getElementById('sidebar').getBoundingClientRect().width`)) - width) < 0.5) return;
      await new Promise((resolve) => setTimeout(resolve, 50));
    }
    throw new Error(`sidebar never reached ${width}px`);
  };

  await js(`document.getElementById('app').classList.add('sidebar-collapsed')`);
  await waitForWidth(0);
  await new Promise((resolve) => setTimeout(resolve, 260));
  const collapsed = await js(measure);
  assert.ok(collapsed.sidebar.width <= 0.5, `collapsed sidebar shrinks to 0px (${collapsed.sidebar.width})`);
  assert.equal(collapsed.sidebar.visibility, 'hidden', 'collapsed sidebar is hidden from focus/visibility');
  assert.equal(collapsed.collapsedControls.visibility, 'visible', 'collapsed: floating top-left controls are visible');
  assert.notEqual(collapsed.compactTabs.display, 'none', 'collapsed: compact Local/Cloud mini toggle stays visible');
  assert.ok(collapsed.chatTitle.left >= collapsed.collapsedControls.right + 4,
    `collapsed: chat title clears floating controls (${collapsed.chatTitle.left} vs ${collapsed.collapsedControls.right})`);

  // Entering exclusive Settings while sidebar is collapsed must hide floating controls.
  await js(`document.getElementById('app').classList.add('settings-mode')`);
  const inSettings = await js(measure);
  assert.equal(inSettings.collapsedControls.display, 'none', 'settings-mode hides floating collapsed controls even when collapsed');
  await js(`document.getElementById('app').classList.remove('settings-mode')`);

  await js(`document.getElementById('app').classList.remove('sidebar-collapsed')`);
  await waitForWidth(256);
  await new Promise((resolve) => setTimeout(resolve, 260));
  const restored = await js(measure);
  assert.equal(restored.sidebar.width, 256, 'expanding restores the 256px sidebar');
  assert.notEqual(restored.scopeTabs.display, 'none', 'expanded again: Local/Cloud switch returns');
  assert.equal(restored.collapsedControls.visibility, 'hidden', 'expanded again: floating controls hide');

  win.destroy();
  console.log('sidebar rail smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

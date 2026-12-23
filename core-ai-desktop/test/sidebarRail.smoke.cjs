// Electron smoke for the collapsed sidebar (icon rail): loads the real styles.css against the
// sidebar DOM the renderer builds and checks that only the section icons survive in the 52px rail —
// the Local/Server switch, the New/refresh row and the session lists must leave no clipped text.
// Run with: .\node_modules\.bin\electron.cmd test\sidebarRail.smoke.cjs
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
      <svg class="brand-mark" viewBox="0 0 140 202"></svg>
      <span class="brand-chip">local</span>
      <button class="sidebar-toggle" type="button">${ic}</button>
    </div>
    <nav id="nav">
      <div class="nav-sessions-row active" id="sessions-row">
        <button class="nav-label active" id="sessions-label" type="button">${ic}<span class="nav-text">Sessions</span></button>
        <button class="collapse-toggle" type="button">${ic}</button>
      </div>
      <div class="sessions-tabs" id="sessions-tabs">
        <button class="sessions-tab active" type="button">Local</button>
        <button class="sessions-tab" type="button">Server</button>
      </div>
      <div class="sessions-actions" id="sessions-actions">
        <button class="sessions-action sessions-action-new" id="new-action" type="button">${ic}<span>New</span></button>
        <button class="sessions-action sessions-action-refresh" type="button">${ic}</button>
      </div>
      <div class="remote-sidebar" id="remote-sidebar">
        <div class="remote-sidebar-host">dev.example.com · stephen</div>
        <button class="remote-sidebar-new" type="button">Chat with a server agent…</button>
        <button class="remote-sidebar-row active" type="button"><span class="remote-sidebar-row-title">Server conversation</span></button>
      </div>
      <div class="session-sub" id="session-sub">
        <div class="session-sub-row"><button class="session-sub-item" type="button"><span class="session-title">A local session</span></button></div>
      </div>
      <button class="nav-item" id="artifacts-nav" type="button">${ic}<span class="nav-text">Artifacts</span></button>
      <button class="nav-item" id="settings-nav" type="button">${ic}<span class="nav-text">Settings</span></button>
    </nav>
    <div id="sidebar-footer">
      <div class="footer-workspace">D:\\core-ai</div>
      <div class="connection-row"><span class="conn-dot server"></span><span class="connection-box"><span class="connection-name">Server</span></span></div>
      <div class="profile-row"><span class="conn-dot"></span><span class="profile-box"><span class="connection-name">Stephen</span></span></div>
    </div>
  </aside>
  <main id="main"><section id="content"></section></main>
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
      rendered: el.checkVisibility(),
      width: rect.width,
      height: rect.height,
      left: rect.left,
      right: rect.right,
    };
  };
  const railWidth = document.getElementById('sidebar').getBoundingClientRect().width;
  const nav = document.getElementById('nav');
  const visible = [...nav.children].filter((child) => getComputedStyle(child).display !== 'none');
  const bleeding = [];
  for (const child of visible) {
    for (const node of [child, ...child.querySelectorAll('*')]) {
      if (getComputedStyle(node).display === 'none' || getComputedStyle(node).visibility === 'hidden') continue;
      const rect = node.getBoundingClientRect();
      if (rect.width === 0 || rect.height === 0) continue;
      if (rect.right > railWidth + 0.5 || rect.left < -0.5) {
        bleeding.push({ cls: node.className || node.tagName, tag: node.tagName, text: (node.textContent || '').trim().slice(0, 24), left: Math.round(rect.left), right: Math.round(rect.right) });
      }
    }
  }
  const footer = document.getElementById('sidebar-footer');
  const footerBleed = [...footer.querySelectorAll('*')].filter((node) => {
    if (getComputedStyle(node).display === 'none' || getComputedStyle(node).visibility === 'hidden') return false;
    const rect = node.getBoundingClientRect();
    if (rect.width === 0 || rect.height === 0) return false;
    return rect.right > railWidth + 0.5 || rect.left < -0.5;
  }).map((node) => ({ cls: node.className, text: (node.textContent || '').trim().slice(0, 24) }));
  return {
    sidebar: { width: railWidth },
    navChildren: [...nav.children].map((child) => ({ cls: child.className, display: getComputedStyle(child).display })),
    navScrollWidth: nav.scrollWidth,
    navClientWidth: nav.clientWidth,
    bleeding,
    footerBleed,
    sessionsLabel: shown('#sessions-label'),
    sessionsText: shown('#sessions-label .nav-text'),
    sessionsTabs: shown('#sessions-tabs'),
    sessionsActions: shown('#sessions-actions'),
    newAction: shown('#new-action'),
    sessionSub: shown('#session-sub'),
    remoteSidebar: shown('#remote-sidebar'),
    settingsNav: shown('#settings-nav'),
    settingsText: shown('#settings-nav .nav-text'),
    sidebarFooter: shown('#sidebar-footer'),
    footerWorkspace: shown('.footer-workspace'),
    connectionBox: shown('.connection-box'),
    profileBox: shown('.profile-box'),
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
  assert.equal(expanded.sidebar.width, 216, 'expanded sidebar is 216px wide');
  assert.notEqual(expanded.sessionsTabs.display, 'none', 'expanded: Local/Server switch is shown');
  assert.notEqual(expanded.sessionsActions.display, 'none', 'expanded: New + refresh are shown');
  assert.notEqual(expanded.newAction.display, 'none', 'expanded: New button is shown');
  assert.notEqual(expanded.sessionSub.display, 'none', 'expanded: local session list is shown');
  assert.notEqual(expanded.sessionsText.display, 'none', 'expanded: Sessions label is written out');

  // The grid column animates over 160ms, and a hidden window can start that animation late.
  const waitForRail = async (width) => {
    for (let i = 0; i < 60; i += 1) {
      if (Math.abs((await js(`document.getElementById('sidebar').getBoundingClientRect().width`)) - width) < 0.5) return;
      await new Promise((resolve) => setTimeout(resolve, 50));
    }
    throw new Error(`sidebar never reached ${width}px`);
  };

  await js(`document.getElementById('app').classList.add('sidebar-collapsed')`);
  await waitForRail(52);
  const collapsed = await js(measure);
  assert.equal(collapsed.sidebar.width, 52, 'rail is 52px wide');
  assert.equal(collapsed.sessionsTabs.display, 'none', 'rail: Local/Server switch is hidden');
  assert.equal(collapsed.sessionsActions.display, 'none', 'rail: New + refresh row is hidden');
  assert.equal(collapsed.newAction.rendered, false, 'rail: New button is not rendered');
  assert.equal(collapsed.sessionSub.display, 'none', 'rail: local session list is hidden');
  assert.equal(collapsed.remoteSidebar.display, 'none', 'rail: server conversation list is hidden');
  assert.equal(collapsed.sessionsText.display, 'none', 'rail: Sessions label keeps only its icon');
  assert.equal(collapsed.settingsText.display, 'none', 'rail: other sections keep only their icon');
  assert.notEqual(collapsed.sessionsLabel.display, 'none', 'rail: the Sessions icon itself stays');
  assert.ok(collapsed.sessionsLabel.width > 30, `rail: Sessions icon keeps a full click target (${collapsed.sessionsLabel.width}px)`);
  assert.equal(collapsed.footerWorkspace.display, 'none', 'rail: footer workspace text is hidden');
  assert.equal(collapsed.connectionBox.display, 'none', 'rail: footer connection text is hidden');
  assert.equal(collapsed.profileBox.display, 'none', 'rail: footer profile text is hidden');
  assert.deepEqual(collapsed.bleeding, [], `rail: no visible sidebar element is clipped by the 52px rail (${JSON.stringify(collapsed.bleeding)})`);
  assert.deepEqual(collapsed.footerBleed, [], `rail: no footer element is clipped (${JSON.stringify(collapsed.footerBleed)})`);
  assert.ok(collapsed.navScrollWidth <= collapsed.navClientWidth + 1, `rail: nav does not overflow (${collapsed.navScrollWidth} vs ${collapsed.navClientWidth})`);

  await js(`document.getElementById('app').classList.remove('sidebar-collapsed')`);
  await waitForRail(216);
  const restored = await js(measure);
  assert.equal(restored.sidebar.width, 216, 'expanding restores the full sidebar');
  assert.notEqual(restored.sessionsTabs.display, 'none', 'expanded again: Local/Server switch returns');
  assert.notEqual(restored.sessionsActions.display, 'none', 'expanded again: New + refresh return');
  assert.notEqual(restored.sessionsText.display, 'none', 'expanded again: Sessions label returns');

  win.destroy();
  console.log('sidebar rail smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

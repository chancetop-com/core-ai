// Electron smoke for the centered engine-backed panels (Settings, Skills, Memory, Hub, Plugins,
// Scheduled tasks): loads the real styles.css against the .panel DOM the renderer builds and
// checks that the content column is centered at its 820px cap and falls back to the gutter when
// the window is narrower than the column. Run with:
// .\node_modules\.bin\electron.cmd test\panelCentering.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-panel-centering-'));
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
    <div class="panel" id="panel">
      <h2>Settings</h2>
      <div class="hint">Engine, built-in skills, approval policy, scheduled tasks and permission rules</div>
      <dl class="settings-grid" id="grid">
        <dt>Workspace</dt><dd>D:\\core-ai</dd>
        <dt>Engine path</dt><dd>D:\\Program Files\\core-ai\\resources\\engine\\core-ai-cli.exe</dd>
      </dl>
      <div class="provider-connection" id="providers"><div class="composer-label">Default connection</div></div>
      <div class="plugin-card" id="card">A plugin card</div>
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
    return { left: r.left, right: r.right, width: r.width, center: r.left + r.width / 2 };
  };
  const panel = document.getElementById('panel');
  const style = getComputedStyle(panel);
  const rect = panel.getBoundingClientRect();
  const padLeft = parseFloat(style.paddingLeft);
  const padRight = parseFloat(style.paddingRight);
  const contentLeft = rect.left + padLeft;
  const contentWidth = panel.clientWidth - padLeft - padRight;
  return {
    viewportWidth: window.innerWidth,
    panel: { left: rect.left, right: rect.right, width: rect.width, center: rect.left + rect.width / 2 },
    padLeft,
    padRight,
    column: { left: contentLeft, width: contentWidth, center: contentLeft + contentWidth / 2 },
    grid: box('#grid'),
    providers: box('#providers'),
    card: box('#card'),
    heading: box('#panel h2'),
  };
})()`;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function near(actual, expected, tolerance = 1.5) {
  return Math.abs(actual - expected) <= tolerance;
}

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 1400, height: 700, useContentSize: true });
  const timeout = setTimeout(() => {
    console.error('panel centering smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;
  const js = (code) => win.webContents.executeJavaScript(code);
  const resize = async (width, height) => {
    win.setContentSize(width, height);
    await sleep(200);
  };

  await sleep(100);
  const wide = await js(measure);
  assert.ok(near(wide.panel.width, wide.viewportWidth - 216), `panel fills the content area (${wide.panel.width}px)`);
  assert.ok(wide.panel.width > 864, `window is wide enough for the centered panel column (${wide.panel.width}px)`);
  assert.ok(near(wide.column.width, 820), `panel content column is capped at 820px (${wide.column.width}px)`);
  assert.ok(near(wide.column.center, wide.panel.center), `panel content column is centered (${wide.column.center} vs ${wide.panel.center})`);
  const expectedPad = (wide.panel.width - 820) / 2;
  assert.ok(near(wide.padLeft, expectedPad) && near(wide.padRight, expectedPad), `panel padding centers the column (${wide.padLeft}/${wide.padRight})`);
  assert.ok(near(wide.grid.width, 820), `settings grid fills the column (${wide.grid.width}px)`);
  assert.ok(near(wide.grid.left, wide.column.left), 'settings grid starts at the column edge');
  assert.ok(near(wide.providers.width, 820), `provider section fills the column (${wide.providers.width}px)`);
  assert.ok(near(wide.card.width, 820), `plugin card fills the column (${wide.card.width}px)`);
  assert.ok(near(wide.heading.left, wide.column.left), 'panel heading starts at the column edge');

  await resize(900, 700);
  const narrow = await js(measure);
  assert.ok(narrow.panel.width < 864, `narrow window shrinks the panel (${narrow.panel.width}px)`);
  assert.ok(near(narrow.padLeft, 22) && near(narrow.padRight, 22), `narrow panel falls back to the 22px gutters (${narrow.padLeft}/${narrow.padRight})`);
  assert.ok(near(narrow.grid.width, narrow.panel.width - 44), `narrow settings grid fills the available width (${narrow.grid.width}px)`);
  assert.ok(near(narrow.grid.left, narrow.panel.left + 22), 'narrow grid starts at the gutter');

  await resize(1400, 700);
  const restored = await js(measure);
  assert.ok(near(restored.column.width, 820), 'widening restores the 820px column');
  assert.ok(near(restored.column.center, restored.panel.center), 'widening restores the centered column');

  win.destroy();
  console.log('panel centering smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

// Electron smoke for the desktop chat markdown typography: loads the real styles.css against
// the same .bubble.md > .md-body structure the renderer builds, and asserts the computed
// rhythm in Chromium. Run with: .\node_modules\.bin\electron.cmd test\chatTypography.smoke.cjs
const { app, BrowserWindow, nativeTheme } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-chat-typography-'));
const page = path.join(dir, 'preview.html');

const html = `<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<link rel="stylesheet" href="file:///${stylesheet.replace(/\\/g, '/')}">
<style>html, body { height: auto; overflow: auto; } .preview { max-width: 900px; }</style>
</head><body><div class="preview"><div class="transcript">
  <div class="msg assistant">
    <div class="role">ASSISTANT</div>
    <div class="bubble md"><div class="md-body">
      <h2 id="h2">Heading</h2>
      <h3 id="h3">Subheading</h3>
      <p id="p1">First paragraph with <code id="inline-code">code</code> and <strong>bold</strong>.</p>
      <p id="p2">Second paragraph with <a id="link" href="https://example.com">link</a>.</p>
      <ul id="ul"><li>item</li><li>item<ul><li>nested</li></ul></li></ul>
      <ul id="tasks"><li><input type="checkbox" checked disabled>done</li><li><input type="checkbox" disabled>todo</li></ul>
      <ul id="tasks-loose"><li><p><input type="checkbox" disabled>loose</p></li></ul>
      <pre id="pre"><code>const x = 1;
const y = 2;</code></pre>
      <table id="table"><thead><tr><th>a</th><th>b</th></tr></thead><tbody><tr><td>1</td><td>2</td></tr></tbody></table>
      <blockquote id="bq"><p>quote</p></blockquote>
      <hr id="hr">
    </div></div>
  </div>
</div>
<div class="right-dock" style="width: 520px">
  <div class="artifact-panel">
    <div class="artifact-preview">
      <div class="artifact-markdown md-body">
        <h2>Heading</h2>
        <h3>Subheading</h3>
        <p>First paragraph with <code>code</code> and <strong>bold</strong>.</p>
        <p>Second paragraph with <a href="https://example.com">link</a>.</p>
        <ul><li>item</li><li>item<ul><li>nested</li></ul></li></ul>
        <pre><code>const x = 1;
const y = 2;</code></pre>
        <table><thead><tr><th>a</th><th>b</th></tr></thead><tbody><tr><td>1</td><td>2</td></tr></tbody></table>
        <blockquote><p>quote</p></blockquote>
        <hr>
      </div>
    </div>
  </div>
</div></div></body></html>`;
writeFileSync(page, html);

function waitForLoad(win) {
  return new Promise((resolve, reject) => {
    win.webContents.once('did-finish-load', resolve);
    win.webContents.once('did-fail-load', (_event, code, description) => reject(new Error(`${code}: ${description}`)));
  });
}

const measure = `(() => {
  const md = document.querySelector('.md-body');
  const p1 = document.getElementById('p1');
  const p2 = document.getElementById('p2');
  const ul = document.getElementById('ul');
  const tasks = document.getElementById('tasks');
  const taskLi = tasks.querySelector('li');
  const looseTasks = document.getElementById('tasks-loose');
  const looseTaskLi = looseTasks.querySelector('li');
  const pre = document.getElementById('pre');
  const table = document.getElementById('table');
  const th = table.querySelector('th');
  const link = document.getElementById('link');
  const bubble = document.querySelector('.bubble.md');
  const text = (id, prop) => getComputedStyle(document.getElementById(id))[prop];
  return {
    lineHeight: getComputedStyle(md).lineHeight,
    paragraphGap: p2.getBoundingClientRect().top - p1.getBoundingClientRect().bottom,
    firstMargin: text('h2', 'marginTop'),
    listPadding: text('ul', 'paddingLeft'),
    taskListPadding: getComputedStyle(tasks).paddingLeft,
    taskListStyle: getComputedStyle(taskLi).listStyleType,
    looseTaskListPadding: getComputedStyle(looseTasks).paddingLeft,
    looseTaskListStyle: getComputedStyle(looseTaskLi).listStyleType,
    preOverflow: text('pre', 'overflowX'),
    preLineHeight: text('pre', 'lineHeight'),
    tableDisplay: text('table', 'display'),
    tableOverflow: text('table', 'overflowX'),
    thBackground: getComputedStyle(th).backgroundColor,
    linkOffset: getComputedStyle(link).textUnderlineOffset,
    bubblePadding: getComputedStyle(bubble).padding,
    bodyBackground: getComputedStyle(document.body).backgroundColor,
    h2Color: text('h2', 'color'),
    lastMargin: text('hr', 'marginBottom'),
  };
})()`;

function near(value, expected, tolerance = 0.75) {
  return Math.abs(parseFloat(value) - expected) <= tolerance;
}

/** Every computed property that defines the markdown reading experience for one .md-body surface. */
function surfaceStyles(rootSelector) {
  const root = document.querySelector(rootSelector);
  const first = (selector) => root.querySelector(selector);
  const cs = (selector, prop) => getComputedStyle(first(selector))[prop];
  const style = (selector, props) => props.map((prop) => cs(selector, prop)).join('|');
  const text = (selector) => first(selector).textContent;
  const paragraphs = [...root.querySelectorAll('p')].filter((p) => p.parentElement === root);
  const p1 = paragraphs[0];
  const p2 = paragraphs[1];
  return {
    lineHeight: getComputedStyle(root).lineHeight,
    paragraphGap: Math.round((p2.getBoundingClientRect().top - p1.getBoundingClientRect().bottom) * 10) / 10,
    paragraphMargin: style('p', ['marginTop', 'marginBottom']),
    firstChildTop: cs('h2', 'marginTop'),
    lastChildBottom: cs('hr', 'marginBottom'),
    h1: style('h2', ['fontSize', 'lineHeight', 'fontWeight', 'color', 'marginTop', 'marginBottom']),
    h3: style('h3', ['fontSize', 'lineHeight', 'fontWeight', 'color', 'marginTop', 'marginBottom']),
    headingTracking: style('h2', ['letterSpacing']),
    strong: style('strong', ['fontWeight']),
    list: style('ul', ['marginTop', 'marginBottom', 'paddingLeft', 'listStyleType']),
    item: style('li', ['marginTop', 'marginBottom', 'paddingLeft']),
    marker: style('li', ['listStyleType']),
    inlineCode: style('p code', ['fontFamily', 'fontSize', 'color', 'backgroundColor', 'borderTopWidth', 'borderTopColor', 'borderRadius', 'paddingLeft']),
    pre: style('pre', ['backgroundColor', 'borderTopColor', 'borderRadius', 'paddingTop', 'paddingLeft', 'marginTop', 'overflowX', 'fontSize', 'lineHeight', 'tabSize']),
    preCode: style('pre code', ['fontFamily', 'fontSize', 'color', 'backgroundColor', 'whiteSpace']),
    link: style('a', ['color', 'textDecorationLine', 'textUnderlineOffset', 'textDecorationThickness']),
    quote: style('blockquote', ['borderLeftWidth', 'borderLeftColor', 'marginTop', 'paddingLeft', 'color']),
    quoteText: style('blockquote p', ['marginTop', 'marginBottom']),
    table: style('table', ['display', 'overflowX', 'maxWidth', 'borderCollapse', 'marginTop', 'fontSize', 'lineHeight']),
    th: style('th', ['backgroundColor', 'borderTopWidth', 'borderTopColor', 'paddingTop', 'paddingLeft', 'fontWeight', 'textAlign']),
    td: style('td', ['borderTopWidth', 'borderTopColor', 'paddingTop', 'paddingLeft', 'verticalAlign']),
    hr: style('hr', ['borderTopWidth', 'borderTopColor', 'marginTop', 'marginBottom']),
    text: [text('h2'), text('p'), text('pre')].join('/'),
  };
}

async function measureSurface(win, rootSelector) {
  return win.webContents.executeJavaScript(`(${surfaceStyles.toString()})(${JSON.stringify(rootSelector)})`);
}

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 1200, height: 900 });
  const timeout = setTimeout(() => {
    console.error('chat typography smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;

  const dark = await win.webContents.executeJavaScript(measure);
  assert.equal(dark.lineHeight, '23.8px', 'markdown body uses 1.7 line height');
  assert.ok(dark.paragraphGap >= 22 && dark.paragraphGap <= 26, `paragraph gap is a blank line (${dark.paragraphGap}px)`);
  assert.equal(dark.firstMargin, '0px', 'first child has no top margin');
  assert.ok(near(dark.listPadding, 23.8), `list indents by 1.7em (${dark.listPadding})`);
  assert.ok(near(dark.taskListPadding, 5.6), `task list hugs the text column (${dark.taskListPadding})`);
  assert.equal(dark.taskListStyle, 'none', 'task list items drop the bullet');
  assert.ok(near(dark.looseTaskListPadding, 5.6), `loose task list also hugs the text column (${dark.looseTaskListPadding})`);
  assert.equal(dark.looseTaskListStyle, 'none', 'loose task list items drop the bullet');
  assert.equal(dark.preOverflow, 'auto', 'code blocks scroll horizontally');
  assert.ok(near(dark.preLineHeight, 18.6), `code line height is 1.55 of 12px (${dark.preLineHeight})`);
  assert.equal(dark.tableDisplay, 'block', 'wide tables can scroll');
  assert.equal(dark.tableOverflow, 'auto', 'wide tables scroll horizontally');
  assert.equal(dark.thBackground, 'rgb(27, 33, 43)', 'table header uses the elevated surface');
  assert.equal(dark.linkOffset, '2px', 'link underline offset is explicit');
  assert.equal(dark.bubblePadding, '11px 14px', 'assistant bubble has the larger padding');
  assert.equal(dark.lastMargin, '0px', 'last child has no bottom margin');

  const chatSurface = await measureSurface(win, '.msg.assistant .md-body');
  const artifactSurface = await measureSurface(win, '.artifact-preview .artifact-markdown');
  assert.deepEqual(artifactSurface, chatSurface, 'artifact preview markdown uses the chat markdown spec');

  nativeTheme.themeSource = 'light';
  const reloaded = waitForLoad(win);
  win.reload();
  await reloaded;
  const light = await win.webContents.executeJavaScript(measure);
  assert.equal(light.bodyBackground, 'rgb(244, 246, 248)', 'light palette applies');
  assert.equal(light.h2Color, 'rgb(47, 138, 78)', 'light heading keeps the terminal hue');

  const lightChat = await measureSurface(win, '.msg.assistant .md-body');
  const lightArtifact = await measureSurface(win, '.artifact-preview .artifact-markdown');
  assert.deepEqual(lightArtifact, lightChat, 'light theme artifact preview matches chat markdown');

  win.destroy();
  console.log('chat typography smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

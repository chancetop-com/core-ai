// Electron smoke for the desktop chat markdown typography: loads the real styles.css against
// the DOM renderMarkdownInto() builds (.md-table scroll wrapper, .code-card with its head) and
// asserts the computed layout in Chromium. Run with: ./node_modules/.bin/electron test/chatTypography.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-chat-typography-'));
const page = path.join(dir, 'preview.html');

const THEMES = [
  ['warm-paper', 'light'], ['crisp-mist', 'light'], ['sage-atelier', 'light'], ['sandstone-rose', 'light'],
  ['obsidian', 'dark'], ['midnight-arctic', 'dark'], ['warm-espresso', 'dark'], ['pine-night', 'dark'],
];
const MIN_CONTRAST = 4.5;

const codeCard = (name, lang, code) => `<div class="code-card" data-t="${name}"><div class="code-card-head">${lang ? `<span>${lang}</span>` : ''}<button type="button" class="code-copy-btn">Copy</button></div><pre><code class="language-${lang}">${code}</code></pre></div>`;
const wideHead = ['Model', 'Provider', 'Input tokens', 'Output tokens', 'Cache read', 'Cache write', 'Cost (USD)', 'Requests'];
const wideRow = ['claude-opus-5-6', 'anthropic', '1,204,332', '88,120', '10,233,120', '402,111', '24.18', '1,024'];
const cells = (tag, values) => values.map((value) => `<${tag} class="is-short" align="right">${value}</${tag}>`).join('');

const sample = `
  <h2 data-t="h2">Heading</h2>
  <h3 data-t="h3">Subheading</h3>
  <p data-t="p1">First paragraph with <code data-t="inline-code">code</code> and <strong>bold</strong>.</p>
  <p data-t="p2">Second paragraph with <a href="https://example.com">link</a>.</p>
  <ul data-t="ul"><li data-t="bullet">item</li><li>item<ul><li>nested</li></ul></li></ul>
  <ul><li data-t="task"><input type="checkbox" checked disabled> done</li><li data-t="task-loose"><p><input type="checkbox" disabled> loose</p></li></ul>
  ${codeCard('short', 'bash', 'make <span class="hljs-built_in">test</span> <span class="hljs-comment"># comment</span>')}
  ${codeCard('long', 'json', `{ <span class="hljs-attr">"path"</span>: <span class="hljs-string">"${'very/long/path/'.repeat(12)}"</span>, <span class="hljs-number">3</span> }`)}
  ${codeCard('tokens', 'ts', '<span class="hljs-keyword">const</span> <span class="hljs-title function_">run</span>: <span class="hljs-type">Runner</span>')}
  ${codeCard('lines', 'ts', 'const first = 1;\nconst second = 2;\nconst third = 3;')}
  <pre data-t="raw-pre">${'raw html pre '.repeat(20)}</pre>
  ${codeCard('diff', 'diff', '<span class="hljs-deletion">- old</span>\n<span class="hljs-addition">+ new</span>')}
  <div class="md-table" data-t="table"><table><thead><tr>${cells('th', wideHead)}</tr></thead><tbody><tr data-t="row">${cells('td', wideRow)}</tr></tbody></table></div>
  <blockquote><p>quote</p></blockquote>
  <hr data-t="hr">`;

const html = `<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<link rel="stylesheet" href="file:///${stylesheet.replace(/\\/g, '/')}">
<style>html, body { height: auto; overflow: auto; }</style>
</head><body>
<div class="transcript"><div class="msg assistant"><div class="bubble md"><div class="md-body" id="chat">${sample}</div></div></div></div>
<div class="right-dock" style="width: 520px"><div class="artifact-panel"><div class="artifact-preview"><div class="artifact-markdown md-body" id="artifact">${sample}</div></div></div></div>
<div class="panel"><div class="file-preview"><div class="bubble md"><div class="md-body" id="memory">${sample}</div></div></div></div>
</body></html>`;
writeFileSync(page, html);

/** Layout facts for one .md-body surface. */
function measureSurface(id) {
  const root = document.getElementById(id);
  const get = (name) => root.querySelector(`[data-t="${name}"]`);
  const rect = (node) => node.getBoundingClientRect();
  const gap = (above, below) => Math.round(rect(get(below)).top - rect(get(above)).bottom);
  const textLeft = (node) => {
    const text = document.createTreeWalker(node, NodeFilter.SHOW_TEXT).nextNode();
    const range = document.createRange();
    range.setStart(text, text.data.search(/\S/));
    range.setEnd(text, text.length);
    return Math.round(range.getBoundingClientRect().left);
  };
  const card = (name) => {
    const node = get(name);
    const pre = node.querySelector('pre');
    const button = node.querySelector('.code-copy-btn');
    const line = document.createRange();
    line.selectNodeContents(pre.querySelector('code'));
    return {
      height: Math.round(rect(node).height),
      codeTop: Math.round(line.getBoundingClientRect().top - rect(node).top),
      buttonBottom: Math.round(rect(button).bottom - rect(node).top),
      buttonRightInset: Math.round(rect(node).right - rect(button).right),
      scrolls: pre.scrollWidth > pre.clientWidth,
      overflowX: getComputedStyle(pre).overflowX,
    };
  };
  const table = get('table');
  const lastCell = get('row').lastElementChild;
  return {
    width: rect(root).width,
    lineHeight: getComputedStyle(root).lineHeight,
    headings: ['h2', 'h3'].map((name) => parseFloat(getComputedStyle(get(name)).fontSize)),
    gaps: { headings: gap('h2', 'h3'), headingBody: gap('h3', 'p1'), paragraphs: gap('p1', 'p2'), leadIn: gap('p2', 'ul') },
    firstMargin: getComputedStyle(get('h2')).marginTop,
    lastMargin: getComputedStyle(get('hr')).marginBottom,
    textLefts: ['bullet', 'task', 'task-loose'].map((name) => textLeft(get(name))),
    taskMarker: getComputedStyle(get('task')).listStyleType,
    rawPreScrolls: get('raw-pre').scrollWidth > get('raw-pre').clientWidth && getComputedStyle(get('raw-pre')).overflowX === 'auto',
    cards: { short: card('short'), long: card('long'), diff: card('diff') },
    table: {
      overflows: table.scrollWidth > table.clientWidth,
      overflowX: getComputedStyle(table).overflowX,
      rowHeight: rect(get('row')).height,
      align: getComputedStyle(lastCell).textAlign,
      headSize: getComputedStyle(table.querySelector('th')).fontSize,
      headBackground: getComputedStyle(table.querySelector('th')).backgroundColor,
    },
  };
}

/** Lowest text contrast against the composited background, across every text node on the surface. */
function lowestContrast(id) {
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = 1;
  const context = canvas.getContext('2d', { willReadFrequently: true });
  const composite = (colors) => {
    context.clearRect(0, 0, 1, 1);
    for (const color of colors) {
      context.fillStyle = color;
      context.fillRect(0, 0, 1, 1);
    }
    return [...context.getImageData(0, 0, 1, 1).data].slice(0, 3);
  };
  const luminance = (rgb) => {
    const [r, g, b] = rgb.map((value) => (value / 255 <= 0.04045 ? value / 255 / 12.92 : ((value / 255 + 0.055) / 1.055) ** 2.4));
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  };
  let lowest = { ratio: Infinity, text: '' };
  const walker = document.createTreeWalker(document.getElementById(id), NodeFilter.SHOW_TEXT);
  while (walker.nextNode()) {
    const text = walker.currentNode.textContent.trim();
    if (!text) continue;
    const backgrounds = [];
    for (let node = walker.currentNode.parentElement; node; node = node.parentElement) backgrounds.unshift(getComputedStyle(node).backgroundColor);
    const color = getComputedStyle(walker.currentNode.parentElement).color;
    const [light, dark] = [luminance(composite(backgrounds)), luminance(composite([...backgrounds, color]))].sort((a, b) => b - a);
    const ratio = (light + 0.05) / (dark + 0.05);
    if (ratio < lowest.ratio) lowest = { ratio: Math.round(ratio * 100) / 100, text };
  }
  return lowest;
}

function assertSurface(name, surface) {
  assert.equal(surface.lineHeight, '26px', `${name}: body line height`);
  assert.deepEqual(surface.headings, [18, 16], `${name}: heading sizes step down but stay above the 15px body`);
  assert.deepEqual(surface.gaps, { headings: 8, headingBody: 8, paragraphs: 16, leadIn: 8 }, `${name}: vertical rhythm`);
  assert.equal(surface.firstMargin, '0px', `${name}: first child has no top margin`);
  assert.equal(surface.lastMargin, '0px', `${name}: last child has no bottom margin`);
  assert.equal(new Set(surface.textLefts).size, 1, `${name}: bullet and task text share one left edge (${surface.textLefts})`);
  assert.equal(surface.taskMarker, 'none', `${name}: task items drop the bullet`);

  const { short, long, diff } = surface.cards;
  assert.equal(short.height, 45, `${name}: a one-line command is one line tall`);
  assert.ok(long.codeTop >= long.buttonBottom, `${name}: Copy never covers wide code (${long.buttonBottom} > ${long.codeTop})`);
  assert.ok(diff.codeTop >= diff.buttonBottom, `${name}: Copy never covers diff bands`);
  assert.ok(long.scrolls && long.overflowX === 'auto', `${name}: wide code scrolls`);
  assert.ok(name === 'memory' || surface.rawPreScrolls, `${name}: a raw HTML pre scrolls inside itself`);
  assert.equal(new Set([short, long, diff].map((card) => card.buttonRightInset)).size, 1, `${name}: Copy stays in the same corner`);

  assert.ok(surface.table.overflows && surface.table.overflowX === 'auto', `${name}: a wide table scrolls`);
  assert.ok(surface.table.rowHeight < 45, `${name}: short cells never break inside a word or number (${surface.table.rowHeight}px row)`);
  assert.equal(surface.table.align, 'right', `${name}: markdown column alignment is honoured`);
  assert.equal(surface.table.headSize, '13px', `${name}: table header size`);
  assert.equal(surface.table.headBackground, 'rgba(0, 0, 0, 0)', `${name}: table header has no fill`);
}

/** Drags with a real mouse across line 2 and past both edges of the card; only line 2 may be selected. */
async function assertLineSelection(win, run) {
  win.webContents.debugger.attach('1.3');
  const mouse = (type, x, y) => win.webContents.debugger.sendCommand('Input.dispatchMouseEvent', { type, x, y, button: 'left', buttons: type === 'mouseReleased' ? 0 : 1, clickCount: 1 });
  const box = await run(() => {
    const card = document.querySelector('#chat [data-t="lines"]');
    card.scrollIntoView({ block: 'center' });
    const line = document.createRange();
    const text = card.querySelector('code').firstChild;
    line.setStart(text, text.data.indexOf('\n') + 1);
    line.setEnd(text, text.data.lastIndexOf('\n'));
    const { left, right, top, height } = line.getBoundingClientRect();
    return { left, right, y: top + height / 2, cardLeft: card.getBoundingClientRect().left, cardRight: card.getBoundingClientRect().right };
  });
  const drags = {
    'from the left padding': [box.cardLeft + 6, box.right + 1],
    'back into the left padding': [box.right + 1, box.cardLeft + 6],
    'to the Copy column': [box.left + 1, box.cardRight - 30],
    'past the card': [box.left + 1, box.cardRight + 12],
  };
  for (const [name, [from, to]] of Object.entries(drags)) {
    await run(() => getSelection().removeAllRanges());
    await mouse('mousePressed', from, box.y);
    await mouse('mouseMoved', (from + to) / 2, box.y);
    await mouse('mouseMoved', to, box.y);
    await mouse('mouseReleased', to, box.y);
    assert.equal((await run(() => getSelection().toString())).trim(), 'const second = 2;', `dragging ${name} selects only that line`);
  }
}

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 860, height: 900 });
  const timeout = setTimeout(() => {
    console.error('chat typography smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();
  await win.loadFile(page);
  const run = (fn, ...args) => win.webContents.executeJavaScript(`(${fn.toString()})(...${JSON.stringify(args)})`);

  for (const surface of ['chat', 'artifact', 'memory']) assertSurface(surface, await run(measureSurface, surface));

  // Whatever the first line's width, it shares the row with the controls or drops below them.
  const covered = await run(() => {
    const card = document.querySelector('#chat [data-t="short"]');
    const code = card.querySelector('code');
    const head = card.querySelector('.code-card-head');
    const original = code.innerHTML;
    card.querySelector('.code-copy-btn').textContent = '✓ Copied';
    const lengths = [];
    for (let length = 40; length <= 110; length += 1) {
      code.textContent = 'x'.repeat(length);
      const line = document.createRange();
      line.selectNodeContents(code);
      const text = line.getBoundingClientRect();
      const controls = head.getBoundingClientRect();
      if (text.right > controls.left && text.top < head.lastElementChild.getBoundingClientRect().bottom) lengths.push(length);
    }
    code.innerHTML = original;
    card.querySelector('.code-copy-btn').textContent = 'Copy';
    return lengths;
  });
  assert.deepEqual(covered, [], 'the controls never cover the first code line');

  await assertLineSelection(win, run);

  for (const [theme, mode] of THEMES) {
    await run((id, value) => {
      document.documentElement.dataset.theme = id;
      document.documentElement.dataset.mode = value;
    }, theme, mode);
    for (const surface of ['chat', 'artifact', 'memory']) {
      const { ratio, text } = await run(lowestContrast, surface);
      assert.ok(ratio >= MIN_CONTRAST, `${theme}/${surface}: "${text}" has contrast ${ratio}`);
    }
  }

  win.destroy();
  console.log('chat typography smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

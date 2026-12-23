// Electron smoke for the streamed panel follow behaviour: loads the real styles.css and the built
// scrollFollow helper into the Thinking panel's DOM shape (.assist-panel > .assist-panel-body.reasoning
// > .reasoning-block), then appends numbered blocks the way the renderer does while a turn streams.
// A new block's header + divider are taller than the 24px follow threshold on their own, so following
// must be judged before the block lands — otherwise #2, #3, … never scroll into view.
// Run with: .\node_modules\.bin\electron.cmd test\reasoningScroll.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync, writeFileSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const stylesheet = path.join(__dirname, '..', 'src', 'renderer', 'styles.css');
const helper = path.join(__dirname, '..', 'dist', 'test', 'scrollFollow.js');
const dir = mkdtempSync(path.join(os.tmpdir(), 'coreai-reasoning-scroll-'));
const page = path.join(dir, 'preview.html');
const fileUrl = (target) => `file:///${target.replace(/\\/g, '/')}`;

const html = `<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<link rel="stylesheet" href="${fileUrl(stylesheet)}">
<style>html, body { height: auto; overflow: auto; } .msg { max-width: 860px; margin: 16px; }</style>
</head><body>
<div class="msg assistant"><div class="bubble md">
  <div class="assist-panel" id="panel">
    <div class="assist-panel-body reasoning" id="scroller"></div>
    <button class="assist-collapse" type="button">Collapse</button>
  </div>
</div></div>
<script>var module = { exports: {} };</script>
<script src="${fileUrl(helper)}"></script>
<script>
  window.scroller = document.getElementById('scroller');
  window.blocks = [];
  window.beginBlock = () => {
    const section = document.createElement('div');
    section.className = 'reasoning-block';
    const head = document.createElement('div');
    head.className = 'reasoning-block-head';
    head.textContent = '#' + (window.blocks.length + 1);
    const body = document.createElement('div');
    body.className = 'reasoning-text';
    section.append(head, body);
    module.exports.appendFollowing(window.scroller, () => window.scroller.append(section));
    const block = { text: '', rendered: '', body };
    window.blocks.push(block);
    return window.blocks.length;
  };
  window.appendChunk = (text) => {
    const block = window.blocks[window.blocks.length - 1];
    block.text += text;
    module.exports.appendFollowing(window.scroller, () => {
      block.body.append(document.createTextNode(block.text.slice(block.rendered.length)));
      block.rendered = block.text;
    });
  };
  window.gap = () => window.scroller.scrollHeight - window.scroller.scrollTop - window.scroller.clientHeight;
  window.overflow = () => window.scroller.scrollHeight - window.scroller.clientHeight;
</script>
</body></html>`;
writeFileSync(page, html);

function waitForLoad(win) {
  return new Promise((resolve, reject) => {
    win.webContents.once('did-finish-load', resolve);
    win.webContents.once('did-fail-load', (_event, code, description) => reject(new Error(`${code}: ${description}`)));
  });
}

async function main() {
  await app.whenReady();
  const win = new BrowserWindow({ show: false, width: 1200, height: 900 });
  const timeout = setTimeout(() => {
    console.error('reasoning scroll smoke timed out');
    app.exit(2);
  }, 30000);
  timeout.unref?.();

  const loaded = waitForLoad(win);
  await win.loadFile(page);
  await loaded;
  const js = (code) => win.webContents.executeJavaScript(code);

  // Layout can settle a tick after a mutation (the scroller's box shrinks when a scrollbar appears);
  // poll until two consecutive reads agree before measuring geometry.
  const stable = async () => {
    const read = () => js(`JSON.stringify({ gap: window.gap(), overflow: window.overflow(), scrollTop: window.scroller.scrollTop, blocks: window.scroller.querySelectorAll('.reasoning-block').length })`);
    let previous = '';
    for (let attempt = 0; attempt < 60; attempt++) {
      const current = await read();
      if (current === previous) return JSON.parse(current);
      previous = current;
      await new Promise((resolve) => setTimeout(resolve, 25));
    }
    return JSON.parse(previous);
  };

  const longThought = Array.from({ length: 30 }, (_, i) => `thought ${i + 1}: weighing the next step carefully`).join('\n');

  // A new section on its own grows the panel past the follow threshold; that is what broke following.
  const sectionGrowth = await js(`(() => {
    const scroller = window.scroller;
    const section = document.createElement('div');
    section.className = 'reasoning-block';
    const head = document.createElement('div');
    head.className = 'reasoning-block-head';
    head.textContent = '#x';
    const body = document.createElement('div');
    body.className = 'reasoning-text';
    body.textContent = 'warm-up line that gives the scroller something to hold';
    section.append(head, body);
    const before = scroller.scrollHeight;
    scroller.append(section);
    const growth = scroller.scrollHeight - before;
    section.remove();
    return growth;
  })()`);
  assert.ok(sectionGrowth >= 24, `a new reasoning section alone exceeds the follow threshold (${sectionGrowth}px)`);

  // Block 1 streams; the panel is capped and scrolls, and text keeps it pinned to the newest line.
  // The frame that first makes the panel overflow shows its scrollbar one tick later, which leaves a
  // sub-threshold gap until the next chunk re-pins — the next chunk below must close it completely.
  await js(`window.beginBlock()`);
  await js(`window.appendChunk(${JSON.stringify(longThought)})`);
  let state = await stable();
  assert.ok(state.overflow > 100, 'the first thought overflows the panel');
  assert.ok(state.gap < 24, `streaming text stays within the follow threshold (${state.gap}px)`);
  await js(`window.appendChunk("\\nnext chunk after the scrollbar settled")`);
  state = await stable();
  assert.ok(state.gap < 1, `the next chunk pins the panel to the bottom (${state.gap}px)`);

  // Block 2 begins while the reader is at the bottom: its header must scroll into view right away,
  // and the text streaming into it must keep following.
  await js(`window.beginBlock()`);
  state = await stable();
  assert.ok(state.gap < 1, `a new block scrolls into view (${state.gap}px)`);
  await js(`window.appendChunk("second thought first line\\nsecond thought second line")`);
  state = await stable();
  assert.ok(state.gap < 1, `a new block keeps following while it streams (${state.gap}px)`);
  await js(`window.appendChunk("\\nthird line of the new block")`);
  state = await stable();
  assert.ok(state.gap < 1, `later chunks of the new block still follow (${state.gap}px)`);

  // A reader who scrolled up to re-read must not be yanked back — neither by new text nor by a new block.
  await js(`window.scroller.scrollTop = 0`);
  state = await stable();
  assert.ok(state.gap > 60, 'the scroller is scrollable');
  await js(`window.appendChunk("\\ntext while the reader is reading earlier")`);
  state = await stable();
  assert.equal(state.scrollTop, 0, 'new text leaves a scrolled-up reader alone');
  await js(`window.beginBlock()`);
  state = await stable();
  assert.equal(state.scrollTop, 0, 'a new block leaves a scrolled-up reader alone');
  assert.equal(state.blocks, 3, 'the new block is still appended');

  // Returning to the bottom re-engages following for both new text and later blocks.
  await js(`window.scroller.scrollTop = window.scroller.scrollHeight`);
  await js(`window.appendChunk("back at the bottom\\nand following again")`);
  state = await stable();
  assert.ok(state.gap < 1, `scrolling back to the bottom resumes following (${state.gap}px)`);
  await js(`window.beginBlock()`);
  state = await stable();
  assert.ok(state.gap < 1, `block 4 scrolls into view after re-engaging (${state.gap}px)`);
  await js(`window.appendChunk(${JSON.stringify(longThought)})`);
  state = await stable();
  assert.ok(state.gap < 1, `block 4 streams at the bottom (${state.gap}px)`);

  win.destroy();
  console.log('reasoning scroll smoke passed');
  app.exit(0);
}

main().catch((error) => {
  console.error(error);
  app.exit(1);
});

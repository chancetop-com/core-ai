// End-to-end smoke for links in a chat: the side panel's browser, a modifier key, the setting, and a
// browser that cannot start. The system browser is replaced by a file that lists what it was asked to open.
// Run with: npm run build && node test/chatLinks.smoke.mjs
// SMOKE_SHOTS=<dir> also saves screenshots.
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { launch, MOD, sleep, throwawayHome, until } from './fixtures/desktopApp.mjs';

const listen = (server) => new Promise((resolve) => { server.listen(0, '127.0.0.1', () => resolve(server.address().port)); });

async function freePort() {
  const server = http.createServer();
  const port = await listen(server);
  await new Promise((resolve) => { server.close(resolve); });
  return port;
}

async function openChat(site, browserPort) {
  const home = throwawayHome();
  const workspace = path.join(home, 'project');
  mkdirSync(workspace);
  const opened = path.join(home, 'opened.txt');
  const mainScript = path.join(home, 'system-browser.cjs');
  writeFileSync(mainScript, `require('electron').shell.openExternal = async (url) => require('node:fs').appendFileSync(${JSON.stringify(opened)}, url + '\\n');\n`);
  const card = { title: 'Report', blocks: [{ type: 'actions', options: [{ label: 'Open report', url: `${site}/card` }] }] };
  const put = (file, text) => {
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(file, text);
  };
  const doc = path.join(workspace, 'docs', 'GLOSSARY_AUDIT_BACKLOG.md');
  const notes = path.join(workspace, 'docs', 'notes.md');
  const lines = path.join(workspace, 'src', 'lines.txt');
  const outside = path.join(home, 'outside.md');
  put(doc, '# Glossary audit\n\nBacklog **items**.\n');
  put(notes, '# Notes\n');
  put(lines, 'one\ntwo\nthree\n');
  put(outside, '# Outside\n');
  const records = [
    { v: 1, seq: 1, ts: 1, turn_id: 't1', kind: 'turn_start', source: 'user', inputs: [{ text: 'Find sources' }] },
    { v: 1, seq: 2, ts: 2, turn_id: 't1', kind: 'assistant_text', text: `Sources:\n\n- [First](${site}/first)\n- [Second](${site}/second)\n- [Third](${site}/third)\n- [Mail](mailto:a@example.com)` },
    { v: 1, seq: 3, ts: 3, turn_id: 't1', kind: 'assistant_text', text: `巡检清单已写入 [GLOSSARY_AUDIT_BACKLOG.md](${pathToFileURL(doc).href})，代码没有改动。\n\n- [notes](docs/notes.md)\n- [lines](${pathToFileURL(lines).href}#L2)\n- [outside](${pathToFileURL(outside).href})` },
    { v: 1, seq: 4, ts: 4, turn_id: 't1', kind: 'custom', name: 'report', card: JSON.stringify(card), data: '{}' },
    { v: 1, seq: 5, ts: 5, turn_id: 't1', kind: 'turn_complete' },
  ];
  const app = await launch({
    home,
    mainScript,
    env: { COREAI_BROWSER_CDP_PORT: String(browserPort) },
    settings: { workspaces: [workspace], lastWorkspace: workspace },
    answers: {
      'session/list': { sessions: [{ sessionId: 's1', title: 'Find sources', status: 'idle', updatedAt: new Date().toISOString() }] },
      'session/resume': { sessionId: 's1', status: 'idle' },
      'session/records': { records, total_turns: 1, max_seq: 5, next_before_seq: null, source: 'transcript' },
    },
  });
  const { run, send, text } = app;
  const session = `[...document.querySelectorAll('#nav *')].filter((node) => node.textContent === 'Find sources').at(-1)`;
  const showChat = async () => {
    await until(() => run(`Boolean(${session})`), 'the session list');
    await run(`${session}.click()`);
    await until(async () => (await text('.bubble.md a')).includes('First'), 'the links');
  };
  /** A real mouse click, so the modifier keys arrive as they would from a person. */
  const clickLink = async (label, modifiers = 0) => {
    const point = await run(`(() => {
      const node = [...document.querySelectorAll('.bubble.md a, .rich-card-button')].find((item) => item.innerText === ${JSON.stringify(label)});
      node.scrollIntoView({ block: 'center' });
      const box = node.getBoundingClientRect();
      return { x: box.x + box.width / 2, y: box.y + box.height / 2 };
    })()`);
    for (const type of ['mousePressed', 'mouseReleased']) {
      await send('Input.dispatchMouseEvent', { type, ...point, button: 'left', clickCount: 1, modifiers });
    }
  };
  const status = () => run('window.coreai.browserStatus()');
  const pages = async () => (await status()).tabs.map((tab) => tab.url.replace(site, ''));
  const system = () => (existsSync(opened) ? readFileSync(opened, 'utf8').trim().split('\n').map((url) => url.replace(site, '')) : []);
  try {
    await showChat();
  } catch (error) {
    await app.close();
    throw error;
  }
  return { ...app, showChat, clickLink, status, pages, system, settings: () => JSON.parse(readFileSync(path.join(home, 'user-data', 'settings.json'), 'utf8')) };
}

async function sidePanel(site) {
  const chat = await openChat(site, await freePort());
  const { run, click, tabs, shot, text, clickLink, status, pages, system } = chat;
  try {
    assert.equal((await status()).running, false);
    await clickLink('First');
    await clickLink('Second');
    await clickLink('Third');
    await until(async () => (await pages()).filter((page) => page !== 'about:blank').length === 3, 'the links clicked while the browser starts');
    assert.deepEqual(await pages(), ['/first', '/second', '/third'], 'a tab for each, and no blank one');
    assert.deepEqual(await tabs(), ['127.0.0.1']);
    await until(async () => (await status()).title === '/third', 'the page to load');
    assert.equal(await run(`document.querySelector('.browser-address').value`), `${site}/third`);
    await shot('chat-links-panel');

    await click('.right-dock-close');
    await clickLink('Open report');
    await until(async () => (await pages()).at(-1) === '/card', 'the link of a card');
    assert.equal((await pages()).length, 4, 'the open pages stay');
    assert.equal(await run(`document.querySelector('.right-dock').hidden`), false, 'a closed panel opens again');
    assert.deepEqual(system(), []);

    await clickLink('First', MOD);
    await until(() => system().length === 1, 'the default browser');
    await clickLink('Mail');
    assert.deepEqual(system(), ['/first']);
    assert.equal((await pages()).length, 4);

    // --- the setting
    await click('.right-dock-close');
    await run(`document.querySelector('[aria-label="Settings"], [title="Settings"]').click()`);
    const choose = async (value) => {
      await until(() => run(`Boolean(document.querySelector('[data-role="chat-link-target"]')?.checkVisibility())`), 'the setting');
      await run(`(() => { const node = document.querySelector('[data-role="chat-link-target"]'); node.value = ${JSON.stringify(value)}; node.dispatchEvent(new Event('change')); })()`);
      await until(() => chat.settings().chatLinkTarget === value, 'the saved setting');
    };
    await until(() => run(`Boolean(document.querySelector('[data-role="chat-link-target"]')?.checkVisibility())`), 'the setting');
    assert.equal(await run(`document.querySelector('[data-role="chat-link-target"]').value`), 'panel');
    assert.ok((await text('.form-row')).some((row) => row.startsWith('Open chat links in')));
    await shot('chat-links-setting');
    await choose('system');
    await click('.settings-back-btn');
    await chat.showChat();
    await clickLink('Second');
    await until(() => system().length === 2, 'the default browser again');
    assert.deepEqual([system(), (await pages()).length], [['/first', '/second'], 4]);
    assert.deepEqual(chat.failures, []);
  } finally {
    await chat.close();
  }
}

async function noBrowser(site) {
  const holder = http.createServer();
  const chat = await openChat(site, await listen(holder));
  try {
    await chat.clickLink('First');
    await until(() => chat.system().length === 1, 'the default browser when the panel has none');
    assert.deepEqual(chat.system(), ['/first']);
    assert.equal((await chat.status()).running, false);
    assert.deepEqual(await chat.tabs(), []);
    assert.deepEqual(chat.failures, []);
  } finally {
    await chat.close();
    holder.close();
  }
}

async function localFiles(site) {
  const chat = await openChat(site, await freePort());
  const { clickLink, text, tabs, system } = chat;
  try {
    await clickLink('GLOSSARY_AUDIT_BACKLOG.md');
    await until(async () => (await text('.files-title'))[0] === 'docs/GLOSSARY_AUDIT_BACKLOG.md', 'the file:// link to open in the Files panel');
    await until(async () => (await text('.files-markdown h1'))[0] === 'Glossary audit', 'the markdown preview');
    assert.ok((await tabs()).includes('Files'));

    await clickLink('lines');
    await until(async () => (await text('.files-title'))[0] === 'src/lines.txt', 'a file:// link with a line fragment');
    await until(async () => (await text('.files-text'))[0]?.includes('three'), 'the text preview');

    await clickLink('notes');
    await until(async () => (await text('.files-title'))[0] === 'docs/notes.md', 'a workspace-relative link');
    await until(async () => (await text('.files-markdown h1'))[0] === 'Notes', 'the relative link preview');

    await clickLink('outside');
    await sleep(200);
    assert.equal((await text('.files-title'))[0], 'docs/notes.md', 'a file outside the folder is left alone');
    assert.deepEqual(system(), []);
    assert.deepEqual(chat.failures, []);
  } finally {
    await chat.close();
  }
}

const server = http.createServer((request, response) => {
  response.setHeader('content-type', 'text/html');
  response.end(`<title>${request.url}</title><h1>${request.url}</h1>`);
});
const site = `http://127.0.0.1:${await listen(server)}`;
try {
  const results = await Promise.allSettled([sidePanel(site), noBrowser(site), localFiles(site)]);
  for (const result of results) if (result.status === 'rejected') throw result.reason;
  console.log('chat links smoke passed');
} finally {
  server.close();
}

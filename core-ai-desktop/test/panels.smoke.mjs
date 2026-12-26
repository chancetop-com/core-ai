// End-to-end smoke for the Changes, Files and Terminal panels: the built app on a real git repository
// with a real shell, and on a first start without any folder.
// Run with: npm run build && node test/panels.smoke.mjs
// SMOKE_SHOTS=<dir> also saves screenshots.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { CTRL, isMac, launch, MOD, SHIFT, throwawayHome, until } from './fixtures/desktopApp.mjs';

const isAlive = (file) => {
  try {
    process.kill(Number(readFileSync(file, 'utf8')), 0);
    return true;
  } catch {
    return false;
  }
};

async function repository() {
  const home = throwawayHome();
  const workspace = path.join(home, 'project');
  const put = (file, text) => {
    mkdirSync(path.dirname(path.join(workspace, file)), { recursive: true });
    writeFileSync(path.join(workspace, file), text);
  };
  const git = (...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.com', '-c', 'commit.gpgsign=false', ...args], { cwd: workspace, stdio: 'pipe' });
  const source = Array.from({ length: 40 }, (_, index) => `export const value${index} = ${index};`);
  put('src/main/values.ts', `${source.join('\n')}\n`);
  put('README.md', '# Project\n\nA **small** project.\n');
  git('init', '-q', '-b', 'main');
  git('add', '.');
  git('commit', '-qm', 'first');
  source[4] = 'export const value4 = 400;';
  source.splice(30, 1);
  put('src/main/values.ts', `${source.join('\n')}\n`);
  put('notes/new file.md', '# New\n');

  const edit = { file_path: path.join(workspace, 'src/main/values.ts'), old_string: 'a', new_string: 'b' };
  const records = [
    { v: 1, seq: 1, ts: 1, turn_id: 't1', kind: 'turn_start', source: 'user', inputs: [{ text: 'Change value4' }] },
    { v: 1, seq: 2, ts: 2, turn_id: 't1', kind: 'tool_start', callId: 'c1', toolName: 'edit_file', arguments: JSON.stringify(edit), diff: '+1,-1\n 4\texport const value3 = 3;\n-5\texport const value4 = 4;\n+5\texport const value4 = 400;\n 6\texport const value5 = 5;\n' },
    { v: 1, seq: 3, ts: 3, turn_id: 't1', kind: 'tool_result', callId: 'c1', toolName: 'edit_file', status: 'success', result: 'Successfully replaced 1 occurrence' },
    { v: 1, seq: 4, ts: 4, turn_id: 't1', kind: 'assistant_text', text: 'Done.' },
    { v: 1, seq: 5, ts: 5, turn_id: 't1', kind: 'turn_complete' },
  ];
  const { send, run, key, type, shot, text, click, tabs, resize, failures, close } = await launch({
    home,
    settings: { workspaces: [workspace], lastWorkspace: workspace },
    answers: {
      'session/list': { sessions: [{ sessionId: 's1', title: 'Change value4', status: 'idle', updatedAt: new Date().toISOString() }] },
      'session/resume': { sessionId: 's1', status: 'idle' },
      'session/records': { records, total_turns: 1, max_seq: 5, next_before_seq: null, source: 'transcript' },
    },
  });
  const alive = (file) => isAlive(path.join(workspace, file));
  try {
    await until(() => run(`[...document.querySelectorAll('#nav *')].some((node) => node.textContent === 'Change value4')`), 'the session list');

    // --- launcher
    await click('.right-dock-toggle');
    const chord = (spec) => (isMac ? spec : spec.replace('⇧⌘', 'Ctrl+Shift+').replace('⌘', 'Ctrl+'));
    assert.deepEqual((await text('.dock-launcher-row')).slice(0, 4), [`Changes ${chord('⇧⌘D')}`, `Browser ${chord('⇧⌘B')}`, `Files ${chord('⇧⌘F')}`, `Terminal ${chord('⌘J')}`]);
    await shot('launcher');

    // --- changes
    await key('d', MOD | SHIFT);
    await until(async () => (await text('.change')).length === 2, 'the changed files');
    await until(async () => (await text('.diff-line')).length > 5, 'the diffs');
    assert.deepEqual(await text('.change-toggle'), ['A notes/new file.md +1', 'M src/main/values.ts +1 −2']);
    assert.ok((await text('.diff-line.add')).some((line) => line.includes('value4 = 400')));
    assert.deepEqual(await text('.panel-summary'), ['main 2 files +2 −2']);
    await shot('changes');
    put('added-later.txt', 'x\n');
    await run(`window.dispatchEvent(new Event('focus'))`);
    await until(async () => (await text('.change')).length === 3, 'a file changed outside the app');

    await run(`[...document.querySelectorAll('#nav *')].filter((node) => node.textContent === 'Change value4').at(-1).click()`);
    await until(async () => (await text('.chat-title'))[0] === 'Change value4', 'the session');
    assert.deepEqual(await tabs(), [], 'another chat starts with its own side pane');
    await key('d', MOD | SHIFT);
    await until(async () => (await text('.change')).length === 3, 'the changes in this session');
    await click('.artifact-scope-btn', 'This chat');
    await until(async () => (await text('.change-toggle'))[0] === '1 src/main/values.ts +1 −1', 'the edits of this chat');
    await until(async () => (await text('.diff-line')).length === 4, 'the recorded diff');
    await shot('changes-chat');

    // --- files
    await click('.change .panel-icon-btn');
    await until(async () => (await text('.files-title'))[0] === 'src/main/values.ts', 'the file opened from its change');
    await until(async () => (await text('.files-text'))[0]?.includes('value4 = 400'), 'the file content');
    assert.deepEqual(await tabs(), ['Changes', 'Files']);
    await until(async () => (await text('.files-row.selected'))[0] === 'values.ts', 'the file in the tree');
    assert.ok(await run(`document.querySelectorAll('.files-text .hljs-keyword').length > 10`), 'code is highlighted');
    await shot('files');
    await run(`(() => { const input = document.querySelector('.files-search-input'); input.value = 'readme'; input.dispatchEvent(new Event('input')); })()`);
    await until(async () => (await text('.files-row')).join() === 'README.md', 'the search result');
    await click('.files-row');
    await until(async () => (await text('.files-markdown h1'))[0] === 'Project', 'the rendered markdown');
    await click('.files-head .panel-icon-btn[aria-label="Mention in chat"]');
    assert.equal(await run(`document.querySelector('.composer textarea').value`), '@README.md ');

    // --- terminal
    await key('j', MOD);
    await until(async () => (await text('.xterm-rows'))[0]?.includes('%'), 'the shell prompt');
    await type('pwd > where.txt; echo $$ > pid.txt; echo "answer $((6*7))"');
    await until(async () => (await text('.xterm-rows'))[0]?.includes('answer 42'), 'the command output');
    assert.equal(readFileSync(path.join(workspace, 'where.txt'), 'utf8').trim(), workspace);
    assert.ok(alive('pid.txt'));
    await shot('terminal');
    const palette = () => run(`Boolean(document.querySelector('.cmdk-dialog')?.checkVisibility())`);
    await key('k', CTRL);
    assert.equal(await palette(), false, 'Ctrl+K belongs to the shell');
    if (isMac) {
      await key('k', MOD);
      await until(palette, 'the command palette from inside a terminal');
      await key('k', MOD);
    }
    await run(`document.querySelector('.terminal-host:not([hidden]) textarea').focus()`);
    await key('j', MOD);
    await until(() => run(`document.querySelector('.right-dock').hidden`), 'the pane to close');
    assert.ok(alive('pid.txt'), 'a hidden terminal keeps running');
    await key('j', MOD);
    await until(async () => (await text('.xterm-rows'))[0]?.includes('answer 42'), 'the same terminal again');
    assert.equal(await run(`document.activeElement.closest('.terminal-pane') !== null`), true, 'the terminal has the keyboard');
    assert.deepEqual(await tabs(), ['Changes', 'Files', 'Terminal']);

    await click('.dock-new-tab-btn');
    await click('.dock-launcher-row', 'Terminal');
    await until(async () => (await text('.xterm-rows'))[0]?.includes('%'), 'the second prompt');
    assert.deepEqual(await tabs(), ['Changes', 'Files', 'Terminal', 'Terminal 2']);
    await type('echo $$ > pid2.txt; exit 3');
    await until(async () => (await text('.xterm-rows'))[0]?.includes('ended with code 3'), 'the exit notice');
    await type('');
    await until(async () => /%\s*$/.test((await text('.xterm-rows'))[0] ?? ''), 'a new shell in the same tab');
    await run(`[...document.querySelectorAll('.dock-tab')].find((node) => node.innerText.trim() === 'Terminal').querySelector('.dock-tab-close').click()`);
    await until(() => !alive('pid.txt'), 'the closed shell to end');
    assert.deepEqual(await tabs(), ['Changes', 'Files', 'Terminal'], 'the remaining terminal is renumbered');

    // --- narrow window, then a reload: no shell may outlive the tabs that reach it
    await resize(1000, 760);
    await click('.dock-tab-trigger', 'Files');
    await shot('files-narrow');
    assert.equal(await run(`document.documentElement.scrollWidth <= window.innerWidth`), true);
    assert.equal((await text('.files-tree')).length, 0, 'the viewer replaces the tree');
    await click('.files-back');
    assert.equal((await text('.files-tree')).length, 1);
    await click('.dock-tab-trigger', 'Terminal');
    await type('echo $$ > pid3.txt');
    await until(() => existsSync(path.join(workspace, 'pid3.txt')) && alive('pid3.txt'), 'the last shell');
    assert.deepEqual(failures, [], 'no uncaught errors');
    await send('Page.reload');
    await until(() => !alive('pid3.txt'), 'the shell to end with its window');
  } finally {
    await close();
  }
}

/** Today's default folder does not exist yet: a panel creates it without losing what was typed. */
async function firstStart() {
  const home = throwawayHome();
  const { run, key, type, shot, text, tabs, failures, close } = await launch({ home, settings: { theme: 'obsidian', colorScheme: 'dark' } });
  try {
    await run(`(() => { const input = document.querySelector('.composer textarea'); input.value = 'half a thought'; input.dispatchEvent(new Event('input', { bubbles: true })); })()`);
    assert.equal(existsSync(path.join(home, '.core-ai', 'workspaces')), false);
    await key('j', MOD);
    await until(async () => (await text('.xterm-rows'))[0]?.includes('%'), 'the shell prompt');
    assert.equal(await run(`document.querySelector('.composer textarea').value`), 'half a thought');
    await type('basename "$(dirname "$PWD")"; ls --color=always / 2>/dev/null || ls -G /');
    await until(async () => (await text('.xterm-rows'))[0]?.includes('workspaces'), 'a shell in the default folder');
    await shot('terminal-dark');
    await key('n', MOD);
    await until(async () => (await tabs()).length === 0 || (await tabs())[0] === 'Terminal', 'a new chat');
    await key('j', MOD);
    await until(async () => (await text('.xterm-rows'))[0]?.includes('workspaces'), 'the terminal carried over to the new chat');
    await key('d', MOD | SHIFT);
    await until(async () => (await text('.panel-message-title'))[0] === 'No files edited yet', 'the chat edits where there is no repository');
    await key('f', MOD | SHIFT);
    await until(async () => (await text('.files-remark'))[0] === 'This folder is empty', 'the empty folder');
    await shot('files-dark');
    assert.deepEqual(await tabs(), ['Terminal', 'Changes', 'Files']);
    assert.deepEqual(failures, [], 'no uncaught errors');
  } finally {
    await close();
  }
}

const results = await Promise.allSettled([repository(), firstStart()]);
for (const result of results) if (result.status === 'rejected') console.error(result.reason);
if (results.some((result) => result.status === 'rejected')) process.exit(1);
console.log('panels smoke passed');

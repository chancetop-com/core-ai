// Pure parts of the side pane: both diff formats, the edits of one chat, and who gets a key press.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import diffModel from '../dist/test/diffModel.js';
import sessionEdits from '../dist/test/sessionEdits.js';
import panelTools from '../dist/test/panelTools.js';

const { parseEngineDiff, parseUnifiedDiff } = diffModel;
const { collectSessionEdits, editedPaths } = sessionEdits;
const { isAppChord, matchPanelTool, PANEL_TOOLS, toolShortcut } = panelTools;
const brief = (hunks) => hunks.map((hunk) => hunk.lines.map((line) => `${line.kind}:${line.oldLine ?? ''}:${line.newLine ?? ''}:${line.text}`));

test('unified diffs keep line numbers, and content that looks like a header', () => {
  const hunks = parseUnifiedDiff([
    'diff --git a/x b/x', '--- a/x', '+++ b/x',
    '@@ -1,3 +1,3 @@ function a()', ' one', '--- two', '+++ 2', ' three\r',
    '@@ -10 +10,2 @@', ' ten', '+eleven', '\\ No newline at end of file', '',
  ].join('\n'));
  assert.deepEqual(brief(hunks), [
    ['context:1:1:one', 'del:2::-- two', 'add::2:++ 2', 'context:3:3:three'],
    ['context:10:10:ten', 'add::11:eleven', 'note:::No newline at end of file'],
  ]);
  assert.equal(hunks[0].context, 'function a()');
  assert.deepEqual(parseUnifiedDiff(''), []);
});

test('engine diffs are split where unchanged lines jump', () => {
  const diff = parseEngineDiff('+2,-1\n 4\tfour\n-5\tfive\n+5\tFIVE\n+6\ttab\there\n 7\tsix\n 40\tforty\n 0\t... (diff truncated)\n');
  assert.deepEqual([diff.additions, diff.deletions], [2, 1]);
  assert.deepEqual(brief(diff.hunks), [
    ['context::4:four', 'del:5::five', 'add::5:FIVE', 'add::6:tab\there', 'context::7:six'],
    ['context::40:forty', 'note:::... (diff truncated)'],
  ]);
  assert.equal(parseEngineDiff('not a diff'), null);
});

const start = (seq, callId, toolName, args, extra = {}) => ({ seq, kind: 'tool_start', callId, toolName, arguments: JSON.stringify(args), ...extra });
const result = (seq, callId, text = 'Successfully replaced', status = 'success') => ({ seq, kind: 'tool_result', callId, status, result: text });

test('the edits of a chat are grouped by file, without the ones that did not happen', () => {
  const records = [
    start(1, 'a', 'edit_file', { file_path: '/ws/src/a.ts' }, { diff: '+1,-1\n' }), result(2, 'a'),
    start(3, 'b', 'write_file', { file_path: '/elsewhere/b.ts' }, { diff: '+9,-0\n' }), result(4, 'b'),
    start(5, 'c', 'edit_file', { file_path: '/ws/refused.ts' }, { diff: '+1,-1\n' }), result(6, 'c', 'Error: old_string not found'),
    start(7, 'd', 'edit_file', { file_path: '/ws/denied.ts' }), result(8, 'd', 'denied', 'failure'),
    start(9, 'e', 'edit_file', { file_path: '/ws/running.ts' }),
    start(10, 'f', 'read_file', { file_path: '/ws/read.ts' }), result(11, 'f'),
    start(12, 'g', 'hash_edit_file', { edits: [{ path: 'src/a.ts' }, { path: 'src/a.ts' }, { path: 'src/c.ts' }] }), result(13, 'g', 'ok'),
  ];
  const { files, unnamed } = collectSessionEdits(records, '/ws');
  assert.deepEqual(files.map((file) => [file.path, file.outside, file.edits.map((edit) => [edit.seq, edit.diff])]), [
    ['src/a.ts', false, [[1, '+1,-1\n'], [12, null]]],
    ['/elsewhere/b.ts', true, [[3, '+9,-0\n']]],
    ['src/c.ts', false, [[12, null]]],
  ]);
  assert.deepEqual(unnamed, []);
});

test('a write whose recorded arguments were cut off is still attributed', () => {
  const cut = '{"file_path": "/ws/a \\"b\\".ts", "content": "import';
  assert.deepEqual(editedPaths(cut), ['/ws/a "b".ts']);
  const record = { seq: 1, kind: 'tool_start', callId: 'a', toolName: 'write_file', arguments_preview: '{"content": "import', arguments_ref: 'blob', diff_preview: '+900,-0\n', diff_ref: 'blob2' };
  const records = [record, result(2, 'a')];
  assert.deepEqual(collectSessionEdits(records, '/ws'), { files: [], unnamed: [1] });
  assert.deepEqual(collectSessionEdits(records, '/ws', new Map([[1, []]])), { files: [], unnamed: [] }, 'and asked for only once');
  const named = collectSessionEdits(records, '/ws', new Map([[1, ['/ws/late.ts']]]));
  assert.deepEqual(named.files.map((file) => [file.path, file.edits[0].partial]), [['late.ts', true]]);
});

const press = (key, modifiers = {}) => ({ key, metaKey: false, ctrlKey: false, altKey: false, shiftKey: false, ...modifiers });

test('shortcuts open their tool, and plain ⌘B stays the sidebar', () => {
  assert.equal(matchPanelTool(press('D', { metaKey: true, shiftKey: true })), 'changes');
  assert.equal(matchPanelTool(press('B', { ctrlKey: true, shiftKey: true })), 'browser');
  assert.equal(matchPanelTool(press('j', { metaKey: true })), 'terminal');
  assert.equal(matchPanelTool(press('b', { metaKey: true })), null);
  assert.equal(matchPanelTool(press('j')), null);
  assert.deepEqual(PANEL_TOOLS.map((spec) => toolShortcut(spec, true)), ['⇧⌘D', '⇧⌘B', '⇧⌘F', '⌘J']);
  assert.equal(toolShortcut(PANEL_TOOLS[0], false), 'Ctrl+Shift+D');
});

test('in a terminal, control keys go to the shell', () => {
  for (const key of ['k', 'n', 'b', 'j', 'c']) {
    assert.equal(isAppChord(press(key, { ctrlKey: true }), true, true), false, `Ctrl+${key} on a Mac`);
    assert.equal(isAppChord(press(key, { metaKey: true }), true, true), true, `⌘${key}`);
  }
  assert.equal(isAppChord(press('k', { ctrlKey: true }), false, true), false);
  assert.equal(isAppChord(press('j', { ctrlKey: true }), false, true), true, 'the terminal can be closed from inside');
  assert.equal(isAppChord(press('D', { ctrlKey: true, shiftKey: true }), false, true), true);
  assert.equal(isAppChord(press('k', { ctrlKey: true }), true, false), true, 'elsewhere nothing changes');
});

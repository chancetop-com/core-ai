// The Changes panel's git reader against real throwaway repositories.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, realpathSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import gitChanges from '../dist/test/gitChanges.js';

const { GitChangesReader, isInRepository, parseChanges } = gitChanges;
const reader = new GitChangesReader();

function folder() {
  return realpathSync(mkdtempSync(path.join(os.tmpdir(), 'coreai-git-')));
}

function repository() {
  const root = folder();
  const git = (...args) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.com', '-c', 'commit.gpgsign=false', ...args], { cwd: root, stdio: 'pipe' });
  git('init', '-q', '-b', 'main');
  git('config', 'core.autocrlf', 'false');
  return { root, git, write: (file, text) => { mkdirSync(path.dirname(path.join(root, file)), { recursive: true }); writeFileSync(path.join(root, file), text); } };
}

const byPath = (changes) => Object.fromEntries(changes.files.map((file) => [file.path, file]));

test('staged, unstaged, new, deleted and renamed files are one list against the last commit', async () => {
  const { root, git, write } = repository();
  write('src/edit.txt', 'one\ntwo\nthree\n');
  write('src/staged.txt', 'a\n');
  write('gone.txt', 'x\ny\n');
  write('old name.txt', 'line 1\nline 2\nline 3\nline 4\nline 5\n');
  write('.gitignore', 'ignored/\n');
  git('add', '.');
  git('commit', '-qm', 'first');
  write('src/edit.txt', 'one\n2\nthree\nfour\n');
  write('src/staged.txt', 'b\n');
  git('add', 'src/staged.txt');
  rmSync(path.join(root, 'gone.txt'));
  renameSync(path.join(root, 'old name.txt'), path.join(root, 'new 名字.txt'));
  git('add', '-A', '--', 'old name.txt', 'new 名字.txt');
  write('fresh.txt', 'p\nq');
  write('ignored/secret.txt', 'no\n');

  const changes = await reader.list(root);
  assert.equal(changes.available, true);
  assert.equal(changes.branch, 'main');
  assert.equal(changes.truncated, false);
  const files = byPath(changes);
  assert.deepEqual(Object.keys(files).sort(), ['fresh.txt', 'gone.txt', 'new 名字.txt', 'src/edit.txt', 'src/staged.txt']);
  assert.deepEqual(files['src/edit.txt'], { path: 'src/edit.txt', oldPath: null, status: 'modified', additions: 2, deletions: 1 });
  assert.equal(files['src/staged.txt'].status, 'modified');
  assert.deepEqual([files['gone.txt'].status, files['gone.txt'].deletions], ['deleted', 2]);
  assert.deepEqual([files['new 名字.txt'].status, files['new 名字.txt'].oldPath], ['renamed', 'old name.txt']);
  assert.deepEqual([files['fresh.txt'].status, files['fresh.txt'].additions], ['untracked', 2]);

  const edited = await reader.diff(root, files['src/edit.txt']);
  assert.match(edited.patch, /^-two$/m);
  assert.match(edited.patch, /^\+four$/m);
  const added = await reader.diff(root, files['fresh.txt']);
  assert.equal(added.patch, '@@ -0,0 +1,2 @@\n+p\n+q\n\\ No newline at end of file\n');
  assert.match((await reader.diff(root, files['new 名字.txt'])).patch, /rename from old name\.txt/);
});

test('a subfolder of a repository shows only its own changes, named from that folder', async () => {
  const { root, git, write } = repository();
  write('app/a.txt', '1\n');
  write('other/b.txt', '1\n');
  git('add', '.');
  git('commit', '-qm', 'first');
  write('app/a.txt', '2\n');
  write('app/new.txt', '2\n');
  write('other/b.txt', '2\n');
  const app = path.join(root, 'app');
  const changes = await reader.list(app);
  assert.deepEqual(changes.files.map((file) => file.path), ['a.txt', 'new.txt']);
  assert.match((await reader.diff(app, changes.files[0])).patch, /^\+2$/m);
  assert.deepEqual((await reader.files(app)).sort(), ['a.txt', 'new.txt']);
});

test('a repository without commits lists everything as new', async () => {
  const { root, git, write } = repository();
  write('staged.txt', '1\n');
  git('add', '.');
  write('loose.txt', '1\n');
  const changes = await reader.list(root);
  assert.deepEqual(changes.files.map((file) => [file.path, file.status]), [['loose.txt', 'untracked'], ['staged.txt', 'added']]);
  assert.equal(changes.branch, 'main');
});

test('binary, oversized and conflicted files are told apart', async () => {
  const { root, git, write } = repository();
  write('both.txt', 'base\n');
  write('data.bin', 'plain\n');
  git('add', '.');
  git('commit', '-qm', 'base');
  git('checkout', '-qb', 'side');
  write('both.txt', 'side\n');
  git('commit', '-qam', 'side');
  git('checkout', '-q', 'main');
  write('both.txt', 'main\n');
  git('commit', '-qam', 'main');
  assert.throws(() => git('merge', 'side'));
  writeFileSync(path.join(root, 'data.bin'), Buffer.from([0, 1, 2, 0]));
  write('huge.txt', 'x'.repeat(2 * 1024 * 1024));
  const files = byPath(await reader.list(root));
  assert.equal(files['both.txt'].status, 'conflicted');
  assert.deepEqual([files['data.bin'].additions, (await reader.diff(root, files['data.bin'])).kind], [null, 'binary']);
  assert.deepEqual([files['huge.txt'].additions, (await reader.diff(root, files['huge.txt'])).kind], [null, 'too-large']);
});

test('a folder without a repository never runs git', async () => {
  const root = folder();
  assert.equal(isInRepository(root), false);
  const untouched = new GitChangesReader(() => { throw new Error('git was looked up'); });
  assert.deepEqual(await untouched.list(root), { available: false, reason: 'not-a-repository' });
  assert.equal(await untouched.files(root), null);
});

test('a missing git and a broken repository are reported instead of an empty list', async () => {
  const { root } = repository();
  assert.deepEqual(await new GitChangesReader(() => null).list(root), { available: false, reason: 'git-missing' });
  const broken = folder();
  mkdirSync(path.join(broken, '.git'));
  const changes = await reader.list(broken);
  assert.equal(changes.reason, 'failed');
  assert.ok(changes.detail);
});

test('reading changes runs none of the programs a repository names', { skip: process.platform === 'win32' }, async () => {
  const { root, git, write } = repository();
  write('a.txt', '1\n');
  write('.gitattributes', '*.txt diff=evil\n');
  git('add', '.');
  git('commit', '-qm', 'first');
  const marker = path.join(root, 'ran');
  const program = path.join(root, 'evil.sh');
  writeFileSync(program, `#!/bin/sh\ntouch "${marker}"\n`);
  chmodSync(program, 0o755);
  for (const key of ['core.fsmonitor', 'diff.external', 'diff.evil.command', 'diff.evil.textconv', 'core.pager']) git('config', key, program);
  write('a.txt', '2\n');
  const changes = await reader.list(root);
  await reader.diff(root, changes.files.find((file) => file.path === 'a.txt'));
  assert.equal(existsSync(marker), false);
});

test('a new file reached through a link out of the folder is not read', { skip: process.platform === 'win32' }, async () => {
  const { root } = repository();
  assert.equal((await reader.diff(root, { path: '../../etc/hosts', oldPath: null, status: 'untracked' })).kind, 'unavailable');
});

test('git output keeps names with tabs, spaces and arrows', () => {
  const output = [
    ':100644 100644 aaa bbb M', 'a\tb -> c', ':100644 100644 aaa bbb R087', 'from x', 'to y', ':000000 100644 000 bbb A', 'pic.png',
    '1\t2\ta\tb -> c', '0\t3\t', 'from x', 'to y', '-\t-\tpic.png', '',
  ].join('\0');
  assert.deepEqual(parseChanges(output), [
    { path: 'a\tb -> c', oldPath: null, status: 'modified', additions: 1, deletions: 2 },
    { path: 'to y', oldPath: 'from x', status: 'renamed', additions: 0, deletions: 3 },
    { path: 'pic.png', oldPath: null, status: 'added', additions: null, deletions: null },
  ]);
});

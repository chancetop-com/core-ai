// The Files panel's reader: listing order, previews by type, search ranking and staying inside the folder.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, realpathSync, symlinkSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import workspaceFiles from '../dist/test/workspaceFiles.js';
import shared from '../dist/test/rankPaths.js';

const { WorkspaceFiles } = workspaceFiles;
const { rankPaths } = shared;
const plain = new WorkspaceFiles(async () => null);

function workspace(files) {
  const root = realpathSync(mkdtempSync(path.join(os.tmpdir(), 'coreai-files-')));
  for (const [file, content] of Object.entries(files)) {
    mkdirSync(path.dirname(path.join(root, file)), { recursive: true });
    writeFileSync(path.join(root, file), content);
  }
  return root;
}

test('folders come first, numbers sort naturally and .git is left out', async () => {
  const root = workspace({ 'b10.txt': '', 'b2.txt': '', 'A.txt': '', 'zed/x.txt': '', '.git/config': '', '.env': '' });
  const listing = await plain.list(root, '');
  assert.deepEqual(listing.entries.map((entry) => entry.name), ['zed', '.env', 'A.txt', 'b2.txt', 'b10.txt']);
  assert.deepEqual((await plain.list(root, 'zed')).entries, [{ name: 'x.txt', path: 'zed/x.txt', kind: 'file', outside: false }]);
});

test('previews are chosen by content, and long text is cut', async () => {
  const root = workspace({ 'a.ts': 'const a = 1;\n', 'p.png': Buffer.from([1, 2]), 'x.dat': Buffer.from([65, 0, 66]), 'long.log': 'y'.repeat(1024 * 1024 + 5) });
  assert.equal((await plain.read(root, 'a.ts')).text, 'const a = 1;\n');
  assert.equal((await plain.read(root, 'p.png')).dataUrl, 'data:image/png;base64,AQI=');
  assert.equal((await plain.read(root, 'x.dat')).kind, 'binary');
  const long = await plain.read(root, 'long.log');
  assert.deepEqual([long.truncated, long.text.length], [true, 1024 * 1024]);
  assert.equal((await plain.read(root, 'nope.txt')).kind, 'missing');
  assert.equal((await plain.read(root, '')).kind, 'missing');
});

test('nothing outside the folder is listed or read', async () => {
  const outside = workspace({ 'secret.txt': 'secret' });
  const root = workspace({ 'in.txt': 'in' });
  for (const target of ['..', '../..', outside]) assert.equal((await plain.list(root, target)).ok, false, target);
  assert.equal((await plain.read(root, path.join(outside, 'secret.txt'))).kind, 'missing');
  assert.equal((await plain.read(root, `../${path.basename(outside)}/secret.txt`)).kind, 'missing');
});

test('links are followed only inside the folder, and never in circles', { skip: process.platform === 'win32' }, async () => {
  const outside = workspace({ 'secret.txt': 'secret' });
  const root = workspace({ 'docs/real.txt': 'real' });
  symlinkSync(path.join(outside, 'secret.txt'), path.join(root, 'leak.txt'));
  symlinkSync(outside, path.join(root, 'leakdir'));
  symlinkSync(path.join(root, 'docs'), path.join(root, 'alias'));
  symlinkSync(root, path.join(root, 'docs', 'loop'));
  const entries = Object.fromEntries((await plain.list(root, '')).entries.map((entry) => [entry.name, entry]));
  assert.deepEqual([entries['leak.txt'].outside, entries.leakdir.outside, entries.alias.outside], [true, true, false]);
  assert.equal(entries.alias.kind, 'dir');
  assert.equal((await plain.list(root, 'docs')).entries.find((entry) => entry.name === 'loop').outside, true);
  assert.equal((await plain.read(root, 'leak.txt')).kind, 'missing');
  assert.equal((await plain.list(root, 'leakdir')).ok, false);
  assert.equal((await plain.read(root, 'alias/real.txt')).text, 'real');
});

test('search skips generated folders without git, and trusts git where there is one', async () => {
  const root = workspace({ 'src/app.ts': '', 'node_modules/app/index.js': '', 'build/app.class': '' });
  assert.deepEqual((await plain.search(root, 'app')).paths, ['src/app.ts']);
  const listed = new WorkspaceFiles(async () => ['build/app.gradle', 'src/app.ts']);
  assert.deepEqual((await listed.search(root, 'APP')).paths, ['src/app.ts', 'build/app.gradle']);
  assert.deepEqual(await plain.search(root, '  '), { paths: [], truncated: false });
});

test('names beat folders, and every term has to match', () => {
  const paths = ['main/other.ts', 'src/domain.ts', 'src/main.ts', 'src/main'];
  assert.deepEqual(rankPaths(paths, 'main', 10).paths, ['src/main', 'src/main.ts', 'src/domain.ts', 'main/other.ts']);
  assert.deepEqual(rankPaths(paths, 'src dom', 10).paths, ['src/domain.ts']);
  assert.deepEqual(rankPaths(paths, 'main', 1), { paths: ['src/main'], truncated: true });
});

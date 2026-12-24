import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { dump, load } from 'js-yaml';
import { orderMacFeed, prepareMacFeed } from '../scripts/prepare-mac-feed.mjs';

const original = load(`
version: 0.1.122
files:
  - url: core-ai-desktop-mac-arm64.zip
    sha512: KrUYIrcxdqmNVwxudgzQPUlxGu9R+Zod6P0icc65nsrIxEV38nS8a4y7rje0TZBIpP2fZg1DuVJ0y08YatP68A==
    size: 161032251
  - url: core-ai-desktop-mac-arm64.dmg
    sha512: JMpIZo+EOvpXXcMX6hsaQrzCWvXGH9isGsIvYMSwPuZNDCycU5TEY5sLDVppWXrfUig0qTXcJLAgGQDXfd+oqg==
    size: 160941536
path: core-ai-desktop-mac-arm64.zip
sha512: KrUYIrcxdqmNVwxudgzQPUlxGu9R+Zod6P0icc65nsrIxEV38nS8a4y7rje0TZBIpP2fZg1DuVJ0y08YatP68A==
releaseDate: '2026-12-24T07:01:19.692Z'
`);

test('the 0.1.122 ZIP-first feed changes only the order of its files', () => {
  const expected = { ...original, files: [...original.files].reverse() };
  const ordered = orderMacFeed(original);
  assert.deepEqual(ordered, expected);
  assert.deepEqual(orderMacFeed(ordered), expected);
});

test('rejects missing, duplicate or invalid file records and inconsistent ZIP metadata', () => {
  const [zip, dmg] = original.files;
  for (const files of [undefined, [zip], [dmg, dmg], [zip, zip], [zip, { ...dmg, size: 0 }],
    [zip, { ...dmg, sha512: 'invalid' }], [zip, { ...dmg, url: 'other.dmg' }]]) {
    assert.throws(() => orderMacFeed({ ...original, files }), /Expected|Invalid/);
  }
  assert.throws(() => orderMacFeed({ ...original, path: dmg.url }), /top-level/);
  assert.throws(() => orderMacFeed({ ...original, sha512: dmg.sha512 }), /top-level/);
});

async function buildFixture(t) {
  const root = await mkdtemp(path.join(tmpdir(), 'mac-feed-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  const release = path.join(root, 'release');
  await mkdir(release);
  await writeFile(path.join(root, 'VERSION'), original.version + '\n');
  const feed = structuredClone(original);
  for (const file of feed.files) {
    const bytes = Buffer.from(file.url.endsWith('.zip') ? 'ZIP archive' : 'DMG');
    await writeFile(path.join(release, file.url), bytes);
    file.size = bytes.length;
    file.sha512 = createHash('sha512').update(bytes).digest('base64');
  }
  feed.sha512 = feed.files[0].sha512;
  const filePath = path.join(release, 'latest-mac.yml');
  await writeFile(filePath, dump(feed));
  return { root, release, feed, filePath };
}

test('legacy clients read the verified DMG checksum and size first, even after a second run', async (t) => {
  const { root, feed, filePath } = await buildFixture(t);
  const [zip, dmg] = feed.files;
  await prepareMacFeed(root, 'darwin');
  const yaml = await readFile(filePath, 'utf8');
  assert.deepEqual(load(yaml), { ...feed, files: [dmg, zip] });
  assert.equal(/(?:^|\n)\s*sha512:\s*([A-Za-z0-9+/=]+)/.exec(yaml)[1], dmg.sha512);
  assert.equal(Number(/(?:^|\n)\s*size:\s*(\d+)/.exec(yaml)[1]), dmg.size);
  await prepareMacFeed(root, 'darwin');
  assert.equal(await readFile(filePath, 'utf8'), yaml);
});

test('rejects changed artifacts before writing the feed', async (t) => {
  const { root, release, feed, filePath } = await buildFixture(t);
  const before = await readFile(filePath, 'utf8');
  const [zip, dmg] = feed.files;
  await writeFile(path.join(release, zip.url), Buffer.alloc(zip.size));
  await assert.rejects(prepareMacFeed(root, 'darwin'), /mismatch.*\.zip/);
  await writeFile(path.join(release, dmg.url), 'truncated');
  await assert.rejects(prepareMacFeed(root, 'darwin'), /mismatch.*\.dmg/);
  assert.equal(await readFile(filePath, 'utf8'), before);
});

test('rejects a stale version or a top-level ZIP checksum ahead of files', async (t) => {
  const { root, feed, filePath } = await buildFixture(t);
  await writeFile(filePath, dump({ ...feed, version: '0.1.121' }));
  await assert.rejects(prepareMacFeed(root, 'darwin'), /VERSION/);
  await writeFile(filePath, dump({ sha512: feed.sha512, ...feed }));
  await assert.rejects(prepareMacFeed(root, 'darwin'), /Legacy clients/);
});

test('non-macOS builds do not require a macOS feed', async () => {
  await prepareMacFeed('missing-build-directory', 'win32');
});

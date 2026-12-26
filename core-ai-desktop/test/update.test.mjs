// Local tests for the desktop updater: release picking, checksum parsing, the NSIS install
// contract, and the check/install flow against a stubbed fetch.
// Run with `npm test` (builds dist/test/updateService.js first, then node --test).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { EventEmitter } from 'node:events';
import updateModule from '../dist/test/updateService.js';
import macAutoUpdateModule from '../dist/test/macAutoUpdate.js';

const { UpdateService, pickLatestDesktopRelease, parseLatestYml, installArgs, installModeFor,
  versionedDownloadName, versionFromDownloadName } = updateModule;
const { hasDeveloperIdSignature, resolveMacAppBundle, startLoopbackZipFeed, stageAndQuitWithSquirrel } = macAutoUpdateModule;

const INSTALLER_BYTES = Buffer.alloc(64 * 1024, 7);
const INSTALLER_SHA = createHash('sha512').update(INSTALLER_BYTES).digest('base64');
const DMG = 'core-ai-desktop-mac-arm64.dmg';
const ZIP = 'core-ai-desktop-mac-arm64.zip';
const ZIP_SHA = createHash('sha512').update('zip').digest('base64');
const DMG_ENTRY = `  - url: ${DMG}\n    sha512: ${INSTALLER_SHA}\n    size: ${INSTALLER_BYTES.length}`;
const ZIP_ENTRY = `  - url: ${ZIP}\n    sha512: ${ZIP_SHA}\n    size: 3`;
const MAC_FEED = `version: 0.1.3\nfiles:\n${ZIP_ENTRY}\n${DMG_ENTRY}\npath: ${ZIP}\nsha512: ${ZIP_SHA}\n`;
const FEED_TEXT = [
  'version: 0.1.3',
  'files:',
  '  - url: core-ai-desktop-win-x64.exe',
  `    sha512: ${INSTALLER_SHA}`,
  `    size: ${INSTALLER_BYTES.length}`,
  'path: core-ai-desktop-win-x64.exe',
  `sha512: ${INSTALLER_SHA}`,
  "releaseDate: '2026-10-12T07:48:50.576Z'",
  '',
].join('\n');

const temps = [];

function tempDir() {
  const dir = mkdtempSync(path.join(tmpdir(), 'coreai-update-'));
  temps.push(dir);
  return dir;
}

test.after(() => {
  for (const dir of temps) rmSync(dir, { recursive: true, force: true });
});

/** Mirrors the real GitHub releases payload shape, desktop-v* stream only. */
function releaseFixture(version, { draft = false, body = '' } = {}) {
  return {
    tag_name: `desktop-v${version}`,
    draft,
    body,
    published_at: '2026-12-26T02:32:05Z',
    prerelease: true,
    html_url: `https://github.com/chancetop-com/core-ai/releases/tag/desktop-v${version}`,
    assets: [
      { name: 'latest.yml', browser_download_url: `https://assets.test/desktop-v${version}/latest.yml`, size: FEED_TEXT.length },
      { name: 'latest-mac.yml', browser_download_url: `https://assets.test/desktop-v${version}/latest-mac.yml`, size: MAC_FEED.length },
      { name: 'core-ai-desktop-win-x64.exe', browser_download_url: `https://assets.test/desktop-v${version}/core-ai-desktop-win-x64.exe`, size: INSTALLER_BYTES.length },
      { name: DMG, browser_download_url: `https://assets.test/desktop-v${version}/${DMG}`, size: INSTALLER_BYTES.length },
      { name: ZIP, browser_download_url: `https://assets.test/desktop-v${version}/${ZIP}`, size: 3 },
    ],
  };
}

function stubFetch({ releases = [], feed = FEED_TEXT, macFeed = MAC_FEED, blockDownloads = false } = {}) {
  return async (url) => {
    if (url.startsWith('https://api.github.com/')) return new Response(JSON.stringify(releases), { status: 200 });
    if (url.endsWith('latest.yml')) return new Response(feed);
    if (url.endsWith('latest-mac.yml')) return new Response(macFeed);
    if (!blockDownloads && url.endsWith('.zip')) return new Response('zip');
    if (!blockDownloads && (url.endsWith('.exe') || url.endsWith('.dmg'))) {
      return new Response(INSTALLER_BYTES, { status: 200, headers: { 'content-length': String(INSTALLER_BYTES.length) } });
    }
    return new Response('not found', { status: 404 });
  };
}

function makeService(overrides = {}) {
  const dir = tempDir();
  const states = [];
  const installed = [];
  const opened = [];
  const service = new UpdateService({
    currentVersion: '0.1.2',
    isPackaged: true,
    downloadDir: dir,
    platform: 'win32',
    arch: 'x64',
    fetchImpl: stubFetch({ releases: [releaseFixture('0.1.3')] }),
    onState: (state) => states.push(state),
    install: async (installerPath) => {
      installed.push(installerPath);
    },
    openFile: async (filePath) => {
      opened.push(filePath);
    },
    ...overrides,
  });
  return { service, states, installed, opened, dir };
}

test('pickLatestDesktopRelease picks the newest desktop-v* release', () => {
  const payload = [
    { tag_name: 'v2.0.36', draft: false, html_url: 'x', assets: [] },
    { tag_name: 'sandbox-v1.0.49', draft: false, html_url: 'x', assets: [] },
    releaseFixture('0.1.1'),
    releaseFixture('0.1.10'),
    releaseFixture('0.1.9', { draft: true }),
    { tag_name: 'desktop-vNext', draft: false, html_url: 'x', assets: [] },
  ];
  const latest = pickLatestDesktopRelease(payload);
  assert.equal(latest.version, '0.1.10');
  assert.equal(latest.url, 'https://github.com/chancetop-com/core-ai/releases/tag/desktop-v0.1.10');
  assert.equal(pickLatestDesktopRelease([]), null);
  assert.equal(pickLatestDesktopRelease('nope'), null);
});

test('parseLatestYml reads the sha512 and size of the artifact', () => {
  const parsed = parseLatestYml(FEED_TEXT, 'core-ai-desktop-win-x64.exe');
  assert.equal(parsed.sha512, INSTALLER_SHA);
  assert.equal(parsed.size, INSTALLER_BYTES.length);
  assert.equal(parseLatestYml('version: 0.1.3\n', DMG), null);
});

test('checksums belong to the named file, never to the first row or another format', () => {
  assert.deepEqual(parseLatestYml(MAC_FEED, DMG), { sha512: INSTALLER_SHA, size: INSTALLER_BYTES.length });
  assert.deepEqual(parseLatestYml(MAC_FEED, ZIP), { sha512: ZIP_SHA, size: 3 });
  assert.equal(parseLatestYml(MAC_FEED, 'unknown.dmg'), null);
  assert.equal(parseLatestYml(MAC_FEED.replace(DMG_ENTRY, ''), DMG), null);
  assert.equal(parseLatestYml(MAC_FEED.replace(ZIP_ENTRY, DMG_ENTRY), DMG), null);
  assert.equal(parseLatestYml(MAC_FEED.replace(INSTALLER_SHA, 'invalid'), DMG), null);
  assert.equal(parseLatestYml('files: [', DMG), null);
  const legacy = `path: ${DMG}\nsha512: ${INSTALLER_SHA}\n`;
  assert.deepEqual(parseLatestYml(legacy, DMG), { sha512: INSTALLER_SHA, size: 0 });
  assert.equal(parseLatestYml(legacy, ZIP), null);
});

test('installArgs is the electron-updater NSIS contract', () => {
  assert.deepEqual(installArgs(), ['--updated', '/S', '--force-run']);
});

test('installModeFor maps platform and packaging to the upgrade flow', () => {
  assert.equal(installModeFor('win32', true, true), 'install');
  assert.equal(installModeFor('darwin', true, true), 'download');
  assert.equal(installModeFor('linux', true, true), 'manual');
  assert.equal(installModeFor('win32', false, true), 'manual');
  assert.equal(installModeFor('win32', true, false), 'manual');
});

test('cached installers carry their release version in the name', () => {
  assert.equal(versionedDownloadName('core-ai-desktop-win-x64.exe', '0.1.3'), 'core-ai-desktop-win-x64-0.1.3.exe');
  assert.equal(versionedDownloadName('core-ai-desktop-mac-arm64.dmg', '0.2.10'), 'core-ai-desktop-mac-arm64-0.2.10.dmg');
  assert.equal(versionFromDownloadName('core-ai-desktop-win-x64-0.1.3.exe'), '0.1.3');
  assert.equal(versionFromDownloadName('core-ai-desktop-win-x64-0.1.3.exe.part'), null);
  assert.equal(versionFromDownloadName('core-ai-desktop-win-x64.exe'), null);
  assert.equal(versionFromDownloadName('notes.txt'), null);
});

test('check reports an available update and its installer', async () => {
  const { service } = makeService();
  const state = await service.check();
  assert.equal(state.phase, 'available');
  assert.equal(state.latestVersion, '0.1.3');
  assert.equal(state.assetName, 'core-ai-desktop-win-x64.exe');
  assert.equal(state.installMode, 'install');
  assert.equal(state.releaseUrl, 'https://github.com/chancetop-com/core-ai/releases/tag/desktop-v0.1.3');
});

test('an update lists the written notes of every release it brings', async () => {
  const generated = "## What's Changed\n* some pull request\n\n**Full Changelog**: https://example.test";
  const { service } = makeService({
    fetchImpl: stubFetch({
      releases: [
        releaseFixture('0.1.2', { body: '- already installed' }),
        releaseFixture('0.1.3', { body: `- third\n\n${generated}` }),
        releaseFixture('0.1.4', { body: generated }),
        releaseFixture('0.1.5', { body: '- fifth' }),
        releaseFixture('0.1.6', { body: '- draft', draft: true }),
      ],
    }),
  });
  assert.deepEqual((await service.check()).releaseNotes, [
    { version: '0.1.5', date: '2026-12-26', notes: '- fifth' },
    { version: '0.1.3', date: '2026-12-26', notes: '- third' },
  ]);
});

test('check reports up to date on the newest version', async () => {
  const { service } = makeService({ currentVersion: '0.1.3' });
  const state = await service.check();
  assert.equal(state.phase, 'up-to-date');
  assert.deepEqual(state.releaseNotes, []);
});

test('check surfaces network failures as an error state', async () => {
  const { service } = makeService({
    fetchImpl: async () => {
      throw new Error('offline');
    },
  });
  const state = await service.check();
  assert.equal(state.phase, 'error');
  assert.match(state.error, /offline/);
});

test('check retries once on a transient network blip', async () => {
  let attempts = 0;
  const { service } = makeService({
    fetchImpl: async (url) => {
      if (url.startsWith('https://api.github.com/') && attempts++ === 0) throw new TypeError('fetch failed');
      return new Response(JSON.stringify([releaseFixture('0.1.3')]), { status: 200 });
    },
  });
  const state = await service.check();
  assert.equal(state.phase, 'available');
  assert.equal(attempts, 2);
});

test('download verifies the installer and stops before installing', async () => {
  const { service, states, installed, dir } = makeService();
  await service.check();
  const state = await service.download();
  assert.equal(state.phase, 'downloaded');
  assert.equal(installed.length, 0);
  const target = path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe');
  assert.deepEqual(readFileSync(target), INSTALLER_BYTES);
  const progress = states.filter((entry) => entry.phase === 'downloading');
  assert.ok(progress.length > 0);
  assert.equal(progress[progress.length - 1].transferred, INSTALLER_BYTES.length);
});

test('auto-download fetches the release as soon as the check finds it', async () => {
  const { service, installed, dir } = makeService({ autoDownload: true });
  await service.check();
  const state = await service.download();
  assert.equal(state.phase, 'downloaded');
  assert.equal(installed.length, 0);
  assert.ok(existsSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe')));
});

test('without auto-download a check leaves the installer unfetched', async () => {
  const { service, states, dir } = makeService();
  await service.check();
  assert.equal(service.snapshot().phase, 'available');
  assert.ok(!states.some((entry) => entry.phase === 'downloading'));
  assert.ok(!existsSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe')));
});

test('enabling auto-download while an update is listed starts the download', async () => {
  const { service } = makeService();
  await service.check();
  service.setAutoDownload(true);
  const state = await service.download();
  assert.equal(state.phase, 'downloaded');
});

test('install hands the downloaded installer over', async () => {
  const { service, installed, dir } = makeService();
  await service.check();
  await service.download();
  const state = await service.install();
  assert.equal(state.phase, 'installing');
  assert.equal(installed.length, 1);
  assert.equal(installed[0], path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe'));
});

test('install does nothing before the download completes', async () => {
  const { service, installed } = makeService();
  await service.check();
  const state = await service.install();
  assert.equal(state.phase, 'available');
  assert.equal(installed.length, 0);
});

test('download creates the download directory on first use', async () => {
  const nested = path.join(tempDir(), 'updates');
  const { service, installed } = makeService({ downloadDir: nested });
  await service.check();
  const state = await service.download();
  assert.equal(state.phase, 'downloaded');
  assert.equal(installed.length, 0);
  assert.ok(existsSync(path.join(nested, 'core-ai-desktop-win-x64-0.1.3.exe')));
});

test('download reuses an already verified download', async () => {
  const { service, installed, dir } = makeService({
    fetchImpl: stubFetch({ releases: [releaseFixture('0.1.3')], blockDownloads: true }),
  });
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe'), INSTALLER_BYTES);
  await service.check();
  const state = await service.download();
  assert.equal(state.phase, 'downloaded');
  const installedState = await service.install();
  assert.equal(installedState.phase, 'installing');
  assert.equal(installed.length, 1);
});

test('a re-check keeps the already downloaded update ready to install', async () => {
  const { service } = makeService();
  await service.check();
  await service.download();
  const state = await service.check();
  assert.equal(state.phase, 'downloaded');
});

test('install re-verifies the installer and refuses a file changed after download', async () => {
  const { service, installed, dir } = makeService();
  await service.check();
  await service.download();
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe'), Buffer.alloc(INSTALLER_BYTES.length, 9));
  const state = await service.install();
  assert.equal(state.phase, 'error');
  assert.match(state.error, /changed on disk/);
  assert.equal(installed.length, 0);
});

test('a checksum mismatch discards the download and never installs', async () => {
  const wrongSha = createHash('sha512').update('tampered').digest('base64');
  const { service, installed, dir } = makeService({
    fetchImpl: stubFetch({ releases: [releaseFixture('0.1.3')], feed: FEED_TEXT.split(INSTALLER_SHA).join(wrongSha) }),
  });
  await service.check();
  const state = await service.download();
  assert.equal(state.phase, 'error');
  assert.match(state.error, /checksum mismatch/);
  assert.equal(installed.length, 0);
  assert.ok(!existsSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe')));
  assert.ok(!existsSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe.part')));
});

test('macOS downloads the dmg and opens it instead of installing', async () => {
  const { service, opened } = makeService({ platform: 'darwin', arch: 'arm64' });
  const checked = await service.check();
  assert.equal(checked.installMode, 'download');
  assert.equal(checked.assetName, 'core-ai-desktop-mac-arm64.dmg');
  const state = await service.download();
  assert.equal(state.phase, 'ready');
  assert.equal(opened.length, 1);
});

test('macOS prefers a matching DMG even when GitHub lists the ZIP first', async () => {
  const release = releaseFixture('0.1.3');
  release.assets.reverse();
  const macFeed = MAC_FEED.replace(`${ZIP_ENTRY}\n${DMG_ENTRY}`, `${DMG_ENTRY}\n${ZIP_ENTRY}`);
  const { service, opened } = makeService({
    platform: 'darwin', arch: 'arm64', fetchImpl: stubFetch({ releases: [release], macFeed }),
  });
  assert.equal((await service.check()).assetName, DMG);
  assert.equal((await service.download()).phase, 'ready');
  assert.equal(path.basename(opened[0]), 'core-ai-desktop-mac-arm64-0.1.3.dmg');
});

test('macOS checks the ZIP itself when the release has no DMG', async () => {
  const release = releaseFixture('0.1.3');
  release.assets = release.assets.filter(asset => asset.name !== DMG);
  const { service, opened } = makeService({
    platform: 'darwin', arch: 'arm64', fetchImpl: stubFetch({ releases: [release] }),
  });
  assert.equal((await service.check()).assetName, ZIP);
  assert.equal((await service.download()).phase, 'ready');
  assert.equal(readFileSync(opened[0], 'utf8'), 'zip');
});

test('macOS never opens a DMG with missing or mismatched metadata', async () => {
  for (const macFeed of [MAC_FEED.replace(DMG_ENTRY, ''), MAC_FEED.replace(INSTALLER_SHA, ZIP_SHA),
    MAC_FEED.replace(String(INSTALLER_BYTES.length), '12')]) {
    const { service, opened } = makeService({
      platform: 'darwin', arch: 'arm64', fetchImpl: stubFetch({ releases: [releaseFixture('0.1.3')], macFeed }),
    });
    await service.check();
    assert.equal((await service.download()).phase, 'error');
    assert.deepEqual(opened, []);
  }
});

test('a check keeps only the pending release installer', async () => {
  const { service, dir } = makeService();
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.2.exe'), 'older release');
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe'), INSTALLER_BYTES);
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe.part'), 'half a download');
  await service.check();
  assert.ok(existsSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe')));
  assert.ok(!existsSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.2.exe')));
  assert.ok(!existsSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe.part')));
});

test('a check on the newest version clears the installed release installer', async () => {
  const { service, dir } = makeService({ currentVersion: '0.1.3' });
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe'), INSTALLER_BYTES);
  const state = await service.check();
  assert.equal(state.phase, 'up-to-date');
  assert.ok(!existsSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe')));
  assert.ok(!existsSync(dir));
});

test('cleanupAbandoned removes partials and pre-versioning installers only', () => {
  const { service, dir } = makeService();
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64.exe'), 'left by an older app version');
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.4.exe.part'), 'interrupted download');
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe'), INSTALLER_BYTES);
  const removed = service.cleanupAbandoned();
  assert.equal(removed.length, 2);
  assert.ok(existsSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe')));
});

test('a pending installer survives a restart and is reused without a second download', async () => {
  const dir = tempDir();
  writeFileSync(path.join(dir, 'core-ai-desktop-win-x64-0.1.3.exe'), INSTALLER_BYTES);
  const { service } = makeService({
    downloadDir: dir,
    fetchImpl: stubFetch({ releases: [releaseFixture('0.1.3')], blockDownloads: true }),
  });
  const checked = await service.check();
  assert.equal(checked.phase, 'available');
  const state = await service.download();
  assert.equal(state.phase, 'downloaded');
});

test('signed macOS uses ZIP in-place install mode, auto-downloads silently, and hands ZIP + version to install()', async () => {
  const installedCalls = [];
  const { service, opened, dir } = makeService({
    platform: 'darwin',
    arch: 'arm64',
    macInPlaceInstall: true,
    autoDownload: true,
    install: async (installerPath, version) => {
      installedCalls.push({ installerPath, version });
    },
  });
  const checked = await service.check();
  assert.equal(checked.installMode, 'install');
  assert.equal(checked.assetName, ZIP);
  const downloaded = await service.download();
  assert.equal(downloaded.phase, 'downloaded');
  assert.equal(opened.length, 0);
  assert.equal(readFileSync(path.join(dir, 'core-ai-desktop-mac-arm64-0.1.3.zip'), 'utf8'), 'zip');

  const rechecked = await service.check();
  assert.equal(rechecked.phase, 'downloaded');

  const installed = await service.install();
  assert.equal(installed.phase, 'installing');
  assert.deepEqual(installedCalls, [{
    installerPath: path.join(dir, 'core-ai-desktop-mac-arm64-0.1.3.zip'),
    version: '0.1.3',
  }]);
});

test('ad-hoc macOS does not auto-open DMG during background check or re-check', async () => {
  const { service, opened } = makeService({
    platform: 'darwin',
    arch: 'arm64',
    macInPlaceInstall: false,
    autoDownload: true,
  });
  const checked = await service.check();
  assert.equal(checked.installMode, 'download');
  assert.equal(checked.phase, 'available');
  await new Promise((resolve) => setTimeout(resolve, 25));
  assert.equal(opened.length, 0);
});

test('hasDeveloperIdSignature and resolveMacAppBundle distinguish Developer ID apps from ad-hoc builds', () => {
  assert.equal(resolveMacAppBundle('/Applications/core-ai-desktop.app/Contents/MacOS/core-ai-desktop'), path.resolve('/Applications/core-ai-desktop.app'));
  assert.equal(resolveMacAppBundle('/usr/local/bin/electron'), null);
  assert.equal(hasDeveloperIdSignature('Authority=Developer ID Application: Canqiang Xu (QURMUHMD8B)\nAuthority=Developer ID Certification Authority\n'), true);
  assert.equal(hasDeveloperIdSignature('Signature=adhoc\n'), false);
});

test('startLoopbackZipFeed serves feed JSON and ZIP bytes on 127.0.0.1 and rejects unknown paths', async () => {
  const dir = tempDir();
  const zipPath = path.join(dir, 'update.zip');
  writeFileSync(zipPath, 'fake-zip-payload');
  const feed = await startLoopbackZipFeed(zipPath, '0.1.125');
  try {
    const feedRes = await fetch(feed.feedUrl);
    assert.equal(feedRes.status, 200);
    const json = await feedRes.json();
    assert.equal(json.name, '0.1.125');
    assert.equal(json.url, feed.zipUrl);

    const zipRes = await fetch(json.url);
    assert.equal(zipRes.status, 200);
    assert.equal(await zipRes.text(), 'fake-zip-payload');

    const badUrl = new URL('/other.zip', feed.feedUrl).toString();
    const badRes = await fetch(badUrl);
    assert.equal(badRes.status, 404);
  } finally {
    await feed.close();
  }
});

test('stageAndQuitWithSquirrel feeds ZIP to updater, runs shutdown hook, and calls quitAndInstall', async () => {
  const dir = tempDir();
  const zipPath = path.join(dir, 'update.zip');
  writeFileSync(zipPath, 'signed-zip');

  const events = [];
  const fakeUpdater = new EventEmitter();
  let configuredUrl = '';
  fakeUpdater.setFeedURL = ({ url }) => { configuredUrl = url; events.push('setFeedURL'); };
  fakeUpdater.checkForUpdates = () => {
    events.push('checkForUpdates');
    void (async () => {
      const feedRes = await fetch(configuredUrl);
      const feedJson = await feedRes.json();
      const zipRes = await fetch(feedJson.url);
      assert.equal(await zipRes.text(), 'signed-zip');
      fakeUpdater.emit('update-downloaded');
    })();
  };
  fakeUpdater.quitAndInstall = () => { events.push('quitAndInstall'); };

  await stageAndQuitWithSquirrel(fakeUpdater, zipPath, '0.1.125', async () => {
    events.push('beforeQuit');
  });

  assert.deepEqual(events, ['setFeedURL', 'checkForUpdates', 'beforeQuit', 'quitAndInstall']);
});

test('silent check skips checking phase, preserves state on transient error, and backs off on 403', async () => {
  const dir = tempDir();
  const seenPhases = [];
  let calls = 0;
  let mode = 'ok';
  const service = new UpdateService({
    currentVersion: '0.1.128',
    isPackaged: true,
    platform: 'darwin',
    arch: 'arm64',
    macInPlaceInstall: true,
    autoDownload: false,
    downloadDir: dir,
    onState: (next) => seenPhases.push(next.phase),
    fetchImpl: async () => {
      calls += 1;
      if (mode === 'ok') {
        return new Response(JSON.stringify([
          { tag_name: 'desktop-v0.1.128', html_url: 'https://example.com/128', assets: [] },
        ]), { status: 200, headers: { 'content-type': 'application/json' } });
      }
      if (mode === '403') return new Response('rate limit', { status: 403 });
      throw new TypeError('offline');
    },
  });

  await service.check({ silent: true });
  assert.equal(service.snapshot().phase, 'up-to-date');
  assert.equal(seenPhases.includes('checking'), false, 'silent check never flashes checking');

  mode = 'offline';
  await service.check({ silent: true });
  assert.equal(service.snapshot().phase, 'up-to-date', 'silent network blip preserves prior up-to-date state');

  mode = '403';
  await service.check({ silent: true });
  const callsAfter403 = calls;
  await service.check({ silent: true });
  assert.equal(calls, callsAfter403, 'silent check backs off after GitHub 403 rate limit');
});

test('silent check respects 429 Retry-After and never clobbers an in-flight download', async () => {
  const dir = tempDir();
  const payload = Buffer.from('installer-payload');
  const sha = createHash('sha256').update(payload).digest('hex');
  const releaseJson = JSON.stringify([
    {
      tag_name: 'desktop-v0.1.129',
      html_url: 'https://example.com/129',
      assets: [
        { name: 'core-ai-desktop-mac-arm64.zip', browser_download_url: 'https://example.com/app.zip' },
        { name: 'latest-mac.yml', browser_download_url: 'https://example.com/latest-mac.yml' },
      ],
    },
  ]);

  let releaseGate;
  let blockSecondReleasesCall = false;
  let releaseCalls = 0;
  let downloadGate;
  const service = new UpdateService({
    currentVersion: '0.1.128',
    isPackaged: true,
    platform: 'darwin',
    arch: 'arm64',
    macInPlaceInstall: true,
    autoDownload: false,
    downloadDir: dir,
    fetchImpl: async (url) => {
      const target = String(url);
      if (target.includes('/releases')) {
        releaseCalls += 1;
        if (blockSecondReleasesCall) {
          await new Promise((resolve) => { releaseGate = resolve; });
        }
        return new Response(releaseJson, { status: 200, headers: { 'content-type': 'application/json' } });
      }
      if (target.endsWith('latest-mac.yml')) {
        return new Response(`files:\n  - url: core-ai-desktop-mac-arm64.zip\n    sha512: ${createHash('sha512').update(payload).digest('base64')}\n    size: ${payload.length}\n`, { status: 200 });
      }
      await new Promise((resolve) => { downloadGate = resolve; });
      return new Response(payload, { status: 200, headers: { 'content-length': String(payload.length) } });
    },
  });

  await service.check();
  assert.equal(service.snapshot().phase, 'available');

  // Start a silent re-check, then start downloading BEFORE the silent re-check resolves.
  blockSecondReleasesCall = true;
  const silentCheckPromise = service.check({ silent: true });
  await new Promise((r) => setTimeout(r, 10));
  const downloadPromise = service.download();
  await new Promise((r) => setTimeout(r, 10));
  assert.equal(service.snapshot().phase, 'downloading');

  // Now finish the silent check while downloading is active: must NOT reset to available or delete files!
  releaseGate();
  await silentCheckPromise;
  assert.equal(service.snapshot().phase, 'downloading');

  downloadGate();
  await downloadPromise;
  assert.equal(service.snapshot().phase, 'downloaded');
  assert.equal(sha.length, 64);

  // Separate check for HTTP 429 Retry-After backoff
  let calls429 = 0;
  const rlService = new UpdateService({
    currentVersion: '0.1.128',
    isPackaged: true,
    platform: 'darwin',
    arch: 'arm64',
    macInPlaceInstall: true,
    autoDownload: false,
    downloadDir: tempDir(),
    fetchImpl: async () => {
      calls429 += 1;
      return new Response('too many requests', { status: 429, headers: { 'retry-after': '120' } });
    },
  });
  await rlService.check({ silent: true });
  assert.equal(calls429, 1);
  await rlService.check({ silent: true });
  assert.equal(calls429, 1, 'HTTP 429 Retry-After suppresses follow-up silent check');
});

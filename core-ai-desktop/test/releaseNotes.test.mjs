// The changelog and what the app announces from it.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { parseChangelog, readChangelog } from '../scripts/changelog.mjs';
import releaseNotesModule from '../dist/test/releaseNotes.js';

const { compareVersions, releasesBetween, unseenReleases, writtenNotes } = releaseNotesModule;
const VERSION = readFileSync(new URL('../VERSION', import.meta.url), 'utf8').trim();
const NOTES_SCRIPT = fileURLToPath(new URL('../scripts/release-notes.mjs', import.meta.url));
const release = (version, notes = `- ${version}`) => ({ version, date: null, notes });
const versions = (releases) => releases.map((entry) => entry.version);

test('the version being released has notes, and releases are listed newest first', () => {
  const releases = readChangelog();
  assert.ok(releases.some((entry) => entry.version === VERSION),
    `CHANGELOG.md needs a "## ${VERSION} (<yyyy-mm-dd>)" section`);
  for (const [index, entry] of releases.entries()) {
    assert.ok(entry.notes, `${entry.version} has no notes`);
    if (index) assert.equal(compareVersions(releases[index - 1].version, entry.version), 1, `${entry.version} is out of order`);
  }
});

test('the changelog leaves out unreleased notes and rejects a mistyped heading', () => {
  const text = '# Title\r\n\r\nIntro\r\n\r\n## Unreleased\r\n\r\n- soon\r\n\r\n## 0.2.0 (2026-12-26)\r\n\r\n- one\r\n- two\r\n';
  assert.deepEqual(parseChangelog(text), [{ version: '0.2.0', date: '2026-12-26', notes: '- one\n- two' }]);
  for (const heading of ['## v0.2.0 (2026-12-26)', '## 0.2.0', '## 0.2.0 (26 Dec)', '## unreleased']) {
    assert.throws(() => parseChangelog(`${heading}\n- one`), /must read/);
  }
});

test('the release script prints one section and fails for a version without one', () => {
  const printed = execFileSync(process.execPath, [NOTES_SCRIPT, VERSION], { encoding: 'utf8' }).trim();
  assert.equal(printed, readChangelog().find((entry) => entry.version === VERSION).notes);
  const missing = spawnSync(process.execPath, [NOTES_SCRIPT, '9.9.9'], { encoding: 'utf8' });
  assert.equal(missing.status, 1);
  assert.match(missing.stderr, /no notes for 9\.9\.9/);
});

test('compareVersions orders dotted versions numerically', () => {
  assert.equal(compareVersions('0.1.3', '0.1.2'), 1);
  assert.equal(compareVersions('0.1.10', '0.1.9'), 1);
  assert.equal(compareVersions('0.2', '0.1.9'), 1);
  assert.equal(compareVersions('0.1.2', '0.1.2'), 0);
  assert.equal(compareVersions('0.1.1', '0.1.2'), -1);
});

test('writtenNotes drops what GitHub generates', () => {
  assert.equal(writtenNotes("- new\n\n## What's Changed\n* pr"), '- new');
  assert.equal(writtenNotes('- new\r\n- more\r\n\r\n**Full Changelog**: https://example.test'), '- new\n- more');
  assert.equal(writtenNotes('**Full Changelog**: https://example.test'), '');
  assert.equal(writtenNotes('<!-- Release notes generated using configuration in .github/release.yml -->\nx'), '');
  assert.equal(writtenNotes(null), '');
});

test('releasesBetween covers skipped versions, newest first', () => {
  const releases = [release('0.1.9'), release('0.1.12'), release('0.1.10', ''), release('0.1.11'), release('0.1.13')];
  assert.deepEqual(versions(releasesBetween(releases, '0.1.9', '0.1.12')), ['0.1.12', '0.1.11']);
  assert.deepEqual(releasesBetween(releases, '0.1.13', '0.1.13'), []);
});

test('an update announces everything since the last version the user saw', () => {
  const releases = [release('0.1.12'), release('0.1.11'), release('0.1.10')];
  assert.deepEqual(versions(unseenReleases(releases, '0.1.10', '0.1.12')), ['0.1.12', '0.1.11']);
  assert.deepEqual(unseenReleases(releases, '0.1.12', '0.1.12'), []);
  assert.deepEqual(unseenReleases(releases, '0.1.13', '0.1.12'), [], 'a downgrade announces nothing');
});

test('without a recorded version only the running one is announced', () => {
  const releases = [release('0.1.12'), release('0.1.11')];
  for (const seen of [undefined, null, '', 'latest', 12]) {
    assert.deepEqual(versions(unseenReleases(releases, seen, '0.1.12')), ['0.1.12']);
  }
  assert.deepEqual(unseenReleases(releases, undefined, '0.1.14'), []);
});

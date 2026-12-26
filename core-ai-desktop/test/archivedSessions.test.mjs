// Local tests for the archive of conversations. Run via `npm test` (builds dist/test/archivedSessions.js).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import archived from '../dist/test/archivedSessions.js';

const { ArchivedSessions } = archived;
const tempFile = () => path.join(mkdtempSync(path.join(os.tmpdir(), 'coreai-archive-')), 'sessions', 'archived.json');

test('archived sessions leave the listing and survive a restart', () => {
  const file = tempFile();
  let clock = 1_000;
  const store = new ArchivedSessions({ file, now: () => ++clock });
  assert.equal(store.add('one', 'First'), true);
  assert.equal(store.add('two', null), true);
  const reopened = new ArchivedSessions({ file });
  assert.deepEqual(reopened.split([{ id: 'one' }, { id: 'two' }, { id: 'three' }]), {
    listed: [{ id: 'three' }],
    archived: [{ sessionId: 'two', title: null, archivedAt: 1_002 }, { sessionId: 'one', title: 'First', archivedAt: 1_001 }],
  });
  assert.deepEqual(readdirSync(path.dirname(file)), ['archived.json']);
});

test('only sessions that still exist in the workspace are reported', () => {
  const store = new ArchivedSessions({ file: tempFile() });
  store.add('gone', 'Deleted by the CLI');
  assert.deepEqual(store.split([{ id: 'here' }]), { listed: [{ id: 'here' }], archived: [] });
});

test('removing tells whether the session was archived', () => {
  const file = tempFile();
  const store = new ArchivedSessions({ file });
  store.add('one', 'First');
  assert.equal(store.remove('one'), true);
  assert.equal(store.remove('one'), false);
  assert.equal(new ArchivedSessions({ file }).has('one'), false);
});

test('restoring that cannot be written keeps the session archived, a session that works again leaves anyway', () => {
  const file = tempFile();
  const store = new ArchivedSessions({ file });
  store.add('one', 'First');
  store.add('two', 'Second');
  assert.equal(store.restore('two'), true);
  assert.equal(new ArchivedSessions({ file }).has('two'), false);
  assert.equal(store.restore('unknown'), true);
  rmSync(path.dirname(file), { recursive: true });
  writeFileSync(path.dirname(file), 'a file where the folder should be');
  assert.equal(store.restore('one'), false);
  assert.equal(store.has('one'), true);
  assert.equal(store.remove('one'), true);
  assert.equal(store.has('one'), false);
});

test('a rename that arrives after archiving reaches the archive', () => {
  const file = tempFile();
  const store = new ArchivedSessions({ file, now: () => 7 });
  store.add('one', 'First');
  store.retitle('one', 'Renamed');
  store.retitle('other', 'Not archived');
  assert.deepEqual(new ArchivedSessions({ file }).split([{ id: 'one' }, { id: 'other' }]).archived, [{ sessionId: 'one', title: 'Renamed', archivedAt: 7 }]);
});

test('archiving twice keeps the first entry', () => {
  let clock = 0;
  const store = new ArchivedSessions({ file: tempFile(), now: () => ++clock });
  store.add('one', 'First');
  store.add('one', 'Second');
  assert.deepEqual(store.split([{ id: 'one' }]).archived, [{ sessionId: 'one', title: 'First', archivedAt: 1 }]);
});

test('an archive that cannot be written says so and hides nothing', () => {
  const blocked = path.join(mkdtempSync(path.join(os.tmpdir(), 'coreai-archive-')), 'blocked');
  writeFileSync(blocked, 'a file where the folder should be');
  const lines = [];
  const store = new ArchivedSessions({ file: path.join(blocked, 'archived.json'), log: (line) => lines.push(line) });
  assert.equal(store.add('one', 'First'), false);
  assert.equal(store.has('one'), false);
  assert.equal(lines.length, 1);
});

test('a damaged file starts an empty archive and bad entries are skipped', () => {
  const file = tempFile();
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, '{ not json');
  assert.equal(new ArchivedSessions({ file }).has('one'), false);
  writeFileSync(file, JSON.stringify({ version: 1, sessions: [null, { sessionId: 3 }, { sessionId: 'ok', title: 5, archivedAt: 'x' }] }));
  assert.deepEqual(new ArchivedSessions({ file }).split([{ id: 'ok' }]).archived, [{ sessionId: 'ok', title: null, archivedAt: 0 }]);
});

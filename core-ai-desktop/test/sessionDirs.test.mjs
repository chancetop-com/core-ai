// Local tests for the workspace -> sessions directory resolution: it must follow the workspace.id
// registry the engine writes, never the basename. Run via `npm test` (builds dist/test/sessionDirs.js).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdirSync, mkdtempSync, realpathSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import sessionDirs from '../dist/test/sessionDirs.js';

const { sessionsDirOf, isSessionFile, hasRecoverableLlmLog, sessionExistsInDir, listWorkspaceSessions, readFirstUserTextFromLlmLog } = sessionDirs;

function home() {
  const root = realpathSync(mkdtempSync(path.join(os.tmpdir(), 'coreai-sessiondirs-')));
  mkdirSync(path.join(root, '.core-ai', 'sessions'), { recursive: true });
  return root;
}

function sessionsBase(root) {
  return path.join(root, '.core-ai', 'sessions');
}

function workspace(root, name, id) {
  const dir = path.join(root, name);
  mkdirSync(path.join(dir, '.core-ai'), { recursive: true });
  if (id) writeFileSync(path.join(dir, '.core-ai', 'workspace.id'), id);
  return dir;
}

function registry(root, entries) {
  writeFileSync(path.join(sessionsBase(root), 'workspaces.json'), JSON.stringify({ version: 1, workspaces: entries }));
}

function owner(root, dir, id, lastPath) {
  const target = path.join(sessionsBase(root), dir);
  mkdirSync(target, { recursive: true });
  writeFileSync(path.join(target, 'owner.json'), JSON.stringify({ id, lastPath }));
}

function hash8(value) {
  return createHash('sha256').update(value, 'utf8').digest('hex').slice(0, 8);
}

test('the registry directory wins over the basename', () => {
  const root = home();
  const ws = workspace(root, 'ws', 'id-a');
  owner(root, 'ws', 'id-b', path.join(root, 'other'));
  registry(root, { 'id-a': { dir: 'ws-a4a58a6b', lastPath: realpathSync(ws) }, 'id-b': { dir: 'ws', lastPath: path.join(root, 'other') } });
  assert.equal(sessionsDirOf(ws, root), path.join(sessionsBase(root), 'ws-a4a58a6b'));
});

test('an unreadable registry is rebuilt from the owner files', () => {
  const root = home();
  const ws = workspace(root, 'ws', 'id-a');
  owner(root, 'ws-1f2e3d4c', 'id-a', realpathSync(ws));
  writeFileSync(path.join(sessionsBase(root), 'workspaces.json'), '{ not json');
  assert.equal(sessionsDirOf(ws, root), path.join(sessionsBase(root), 'ws-1f2e3d4c'));
});

test('a missing registry is not rebuilt, so the engine directory choice decides', () => {
  const root = home();
  const ws = workspace(root, 'ws', 'id-a');
  owner(root, 'ws-1f2e3d4c', 'id-a', realpathSync(ws));
  assert.equal(sessionsDirOf(ws, root), path.join(sessionsBase(root), 'ws'));
});

test('an unclaimed workspace keeps the basename', () => {
  const root = home();
  const ws = workspace(root, 'ws', null);
  assert.equal(sessionsDirOf(ws, root), path.join(sessionsBase(root), 'ws'));
});

test('a basename owned by another workspace falls back to the hashed directory', () => {
  const root = home();
  const ws = workspace(root, 'ws', 'id-a');
  owner(root, 'ws', 'id-b', path.join(root, 'other'));
  assert.equal(sessionsDirOf(ws, root), path.join(sessionsBase(root), `ws-${hash8('id-a')}`));
});

test('a copied workspace never reads the original sessions directory', () => {
  const root = home();
  const original = workspace(root, 'original', 'id-a');
  const copy = workspace(root, 'copy', 'id-a');
  owner(root, 'ws', 'id-a', realpathSync(original));
  registry(root, { 'id-a': { dir: 'ws', lastPath: realpathSync(original) } });
  const resolved = sessionsDirOf(copy, root);
  assert.notEqual(resolved, path.join(sessionsBase(root), 'ws'));
  assert.equal(path.basename(resolved), `copy-${hash8('id-a')}-detached`);
});

test('subagent thread files are not sessions', () => {
  assert.equal(isSessionFile('cli-20261215-102525-9uot.data'), true);
  assert.equal(isSessionFile('cli-20261215-102525-9uot~sub~sa-0f0c3553.data'), false);
  assert.equal(isSessionFile('cli-20261215-102525-9uot~sub~_index.data'), false);
  assert.equal(isSessionFile('cli-20261215-102525-9uot.events.jsonl'), false);
});

test('listWorkspaceSessions and sessionExistsInDir include recoverable llm-only sessions and ignore uncommitted residue', () => {
  const root = home();
  const dir = path.join(sessionsBase(root), 'ws');
  mkdirSync(dir, { recursive: true });
  writeFileSync(path.join(dir, 'both.data'), JSON.stringify({ messages: [] }));
  writeFileSync(path.join(dir, 'both.llm.jsonl'), '');
  const openTurn = JSON.stringify({
    v: 1, kind: 'llm_message', turn_id: 't1', seq: 1, role: 'USER',
    payload_json: JSON.stringify({ role: 'USER', content: [{ type: 'TEXT', text: 'cut off' }] }),
  });
  writeFileSync(path.join(dir, 'killed.llm.jsonl'), `${openTurn}\n`);
  writeFileSync(path.join(dir, 'stopped.llm.jsonl'), `${openTurn}\n${JSON.stringify({ v: 1, kind: 'turn_rewind', turn_id: 't1' })}\n`);
  writeFileSync(path.join(dir, 'recoverable.llm.jsonl'), [
    JSON.stringify({
      v: 1, kind: 'llm_message', turn_id: 't1', seq: 1, role: 'USER',
      payload_json: JSON.stringify({ role: 'USER', content: [{ type: 'TEXT', text: 'hello from llm log' }] }),
    }),
    JSON.stringify({ v: 1, kind: 'turn_commit', turn_id: 't1', turn_seq: 1, first_llm_seq: 1, last_llm_seq: 1 }),
  ].join('\n') + '\n');
  writeFileSync(path.join(dir, 'recoverable~sub~child.llm.jsonl'), [
    JSON.stringify({
      v: 1, kind: 'llm_message', turn_id: 't1', seq: 1, role: 'USER',
      payload_json: JSON.stringify({ role: 'USER', content: [{ type: 'TEXT', text: 'subagent' }] }),
    }),
    JSON.stringify({ v: 1, kind: 'turn_commit', turn_id: 't1', turn_seq: 1, first_llm_seq: 1, last_llm_seq: 1 }),
  ].join('\n') + '\n');

  const listedIds = listWorkspaceSessions(dir).map((entry) => entry.id).sort();
  assert.deepEqual(listedIds, ['both', 'killed', 'recoverable']);
  assert.equal(sessionExistsInDir(dir, 'both'), true);
  assert.equal(sessionExistsInDir(dir, 'recoverable'), true);
  assert.equal(sessionExistsInDir(dir, 'killed'), true, 'a session killed in its first turn is still there');
  assert.equal(sessionExistsInDir(dir, 'stopped'), false);
  assert.equal(hasRecoverableLlmLog(dir, 'uncommitted'), false);
  assert.equal(hasRecoverableLlmLog(dir, 'recoverable~sub~child'), false);
  assert.equal(readFirstUserTextFromLlmLog(dir, 'recoverable'), 'hello from llm log');
});

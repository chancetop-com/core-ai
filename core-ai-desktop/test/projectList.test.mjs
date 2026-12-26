// Local tests for the sidebar's project list: what opening, pinning and removing a project keeps.
// Run via `npm test` (builds dist/test/projectList.js).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import projectList from '../dist/test/projectList.js';

const { RECENT_PROJECT_LIMIT, listProjects, normalizeProjects, openProject, pinProject, removeProject, restoreProject } = projectList;
const at = (name) => path.resolve('/projects', name);
const many = Array.from({ length: RECENT_PROJECT_LIMIT }, (_, index) => at(`p${index}`));

test('opening a project puts it first and drops the oldest beyond the limit', () => {
  const next = openProject({ workspaces: many }, at('new'));
  assert.deepEqual(next.workspaces, [at('new'), ...many.slice(0, -1)]);
  assert.equal(next.lastWorkspace, at('new'));
  assert.deepEqual(openProject(next, at('p3')).workspaces.slice(0, 2), [at('p3'), at('new')]);
});

test('a pinned project survives any number of newer ones and takes no recent slot', () => {
  let settings = pinProject({ workspaces: many }, many.at(-1), true);
  for (let index = 0; index < 20; index++) settings = openProject(settings, at(`later${index}`));
  assert.ok(settings.workspaces.includes(many.at(-1)));
  assert.equal(settings.workspaces.length, RECENT_PROJECT_LIMIT + 1);
  assert.deepEqual(settings.pinnedWorkspaces, [many.at(-1)]);
});

test('unpinning keeps the project listed until a new one is opened', () => {
  const pinned = { workspaces: [...many, at('old')], pinnedWorkspaces: [at('old')] };
  const unpinned = pinProject(pinned, at('old'), false);
  assert.deepEqual(unpinned.pinnedWorkspaces, []);
  const isListed = (settings) => listProjects(settings, at('today')).some((project) => project.path === at('old'));
  assert.ok(isListed(unpinned));
  assert.ok(isListed(normalizeProjects(JSON.parse(JSON.stringify(unpinned)))), 'nor does the next start drop it');
  assert.ok(isListed(openProject(unpinned, at('p2'))), 'nor opening a project that is already listed');
  assert.ok(!isListed(openProject(unpinned, at('new'))));
});

test('undoing a removal puts the project and its pin back where they were', () => {
  const before = normalizeProjects({ workspaces: [at('a'), at('b'), at('c')], pinnedWorkspaces: [at('c'), at('b')], lastWorkspace: at('a') });
  const removed = removeProject(before, at('b'));
  assert.deepEqual(restoreProject(removed, before, at('b')), before);
  const meanwhile = openProject(removed, at('new'));
  assert.deepEqual(restoreProject(meanwhile, before, at('b')).workspaces, [at('new'), at('a'), at('b'), at('c')]);
  assert.equal(restoreProject(meanwhile, before, at('b')).lastWorkspace, at('new'));
  assert.deepEqual(restoreProject(removeProject(before, at('c')), before, at('c')).workspaces, before.workspaces);
  assert.deepEqual(restoreProject(before, before, at('b')), before, 'a project that is listed again stays as it is');
});

test('removing a project forgets its pin and that it was the last one opened', () => {
  const settings = { workspaces: [at('a'), at('b')], pinnedWorkspaces: [at('a')], lastWorkspace: at('a') };
  assert.deepEqual(removeProject(settings, at('a')), { workspaces: [at('b')], pinnedWorkspaces: [], lastWorkspace: undefined });
  assert.equal(removeProject(settings, at('b')).lastWorkspace, at('a'));
  assert.deepEqual(settings.workspaces, [at('a'), at('b')]);
});

test('a removed project stays removed when the settings are read again', () => {
  const stored = JSON.parse(JSON.stringify(removeProject({ workspaces: [at('a'), at('b')], lastWorkspace: at('a') }, at('a'))));
  assert.deepEqual(normalizeProjects(stored).workspaces, [at('b')]);
});

test('a spelling variant of the same folder is the same project', () => {
  const variant = `${at('a')}${path.sep}`;
  assert.deepEqual(removeProject({ workspaces: [at('a')], pinnedWorkspaces: [at('a')] }, variant).workspaces, []);
  assert.deepEqual(openProject({ workspaces: [at('a'), at('b')] }, variant).workspaces, [variant, at('b')]);
});

test('a damaged settings file still gives a usable list', () => {
  const loaded = normalizeProjects({ workspaces: [at('a'), 7, null, '', at('a')], pinnedWorkspaces: 'nope', lastWorkspace: at('b') });
  assert.deepEqual(loaded, { workspaces: [at('b'), at('a')], pinnedWorkspaces: [], lastWorkspace: at('b') });
  assert.deepEqual(normalizeProjects({}), { workspaces: [], pinnedWorkspaces: [], lastWorkspace: undefined });
  assert.deepEqual(normalizeProjects({ pinnedWorkspaces: [at('p')] }).workspaces, [at('p')]);
});

test('the list shows pinned projects first, latest pin on top, and always today’s default', () => {
  let settings = { workspaces: [at('a'), at('b'), at('c')] };
  settings = pinProject(pinProject(settings, at('b'), true), at('c'), true);
  assert.deepEqual(listProjects(settings, at('today')), [
    { path: at('c'), pinned: true },
    { path: at('b'), pinned: true },
    { path: at('a'), pinned: false },
    { path: at('today'), pinned: false },
  ]);
  assert.deepEqual(listProjects({ workspaces: [at('today')] }, at('today')), [{ path: at('today'), pinned: false }]);
});

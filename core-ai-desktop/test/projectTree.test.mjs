// Local tests for what the sidebar's project list shows. Run via `npm test` (builds dist/test/projectTree.js).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import projectTree from '../dist/test/projectTree.js';

const { archivedRows, sessionPageLimit, visibleProjects } = projectTree;
const project = (path, count = 0, rest = {}) => ({ path, count, ...rest });

test('an empty project is listed only while it is open or pinned', () => {
  const projects = [project('/empty'), project('/open'), project('/used', 2)];
  assert.deepEqual(visibleProjects(projects, '/open', null), ['/open', '/used']);
  assert.deepEqual(visibleProjects([project('/empty', 0, { pinned: true }), ...projects.slice(1)], '/open', null), ['/empty', '/open', '/used']);
});

test('today’s default is listed once it has a conversation, or while the user is in it', () => {
  const projects = (count, rest) => [project('/used', 2), project('/today', count, rest)];
  assert.deepEqual(visibleProjects(projects(0), '/used', '/today'), ['/used']);
  assert.deepEqual(visibleProjects([project('/used', 2)], '/used', '/today'), ['/used'], 'summaries from before midnight');
  assert.deepEqual(visibleProjects(projects(1), '/used', '/today'), ['/used', '/today']);
  assert.deepEqual(visibleProjects(projects(0, { archivedSessions: [{ sessionId: 's', title: 'S', archivedAt: 1 }] }), '/used', '/today'), ['/used', '/today']);
  assert.deepEqual(visibleProjects(projects(0), '/today', '/today'), ['/used', '/today']);
  assert.deepEqual(visibleProjects(projects(0), null, '/today'), ['/used', '/today'], 'its folder does not exist before the first message');
});

test('a project whose conversations are all archived stays listed', () => {
  const archivedSessions = [{ sessionId: 's', title: 'S', archivedAt: 1 }];
  assert.deepEqual(visibleProjects([project('/put-away', 0, { archivedSessions }), project('/none', 0, { archivedSessions: [] })], null, null), ['/put-away']);
});

test('pinned projects stay above the open one', () => {
  const projects = [project('/pin', 1, { pinned: true }), project('/open', 1), project('/used', 2)];
  assert.deepEqual(visibleProjects(projects, '/open', null), ['/pin', '/open', '/used']);
});

test('the open project is listed before its summary has been read', () => {
  const projects = [project('/pin', 1, { pinned: true }), project('/used', 2)];
  assert.deepEqual(visibleProjects(projects, '/new', null), ['/pin', '/new', '/used']);
  assert.deepEqual(visibleProjects([], null, '/today'), ['/today']);
  assert.deepEqual(visibleProjects([], null, null), []);
  assert.deepEqual(visibleProjects([project('/used', 2)], null, '/today'), ['/used', '/today'], 'summaries from before midnight');
});

test('archived conversations of all projects come in one list, latest first', () => {
  const rows = archivedRows([
    project('/a', 0, { archivedSessions: [{ sessionId: 'a1', title: 'A', archivedAt: 1 }] }),
    project('/b', 3, { archivedSessions: [{ sessionId: 'b1', title: null, archivedAt: 5 }] }),
    project('/c', 1),
  ]);
  assert.deepEqual(rows, [
    { sessionId: 'b1', title: null, archivedAt: 5, workspace: '/b' },
    { sessionId: 'a1', title: 'A', archivedAt: 1, workspace: '/a' },
  ]);
});

test('a page makes room for archived sessions within the engine’s limit', () => {
  assert.equal(sessionPageLimit(10, 0), 10);
  assert.equal(sessionPageLimit(10, 7), 17);
  assert.equal(sessionPageLimit(10, 5_000), 200);
});

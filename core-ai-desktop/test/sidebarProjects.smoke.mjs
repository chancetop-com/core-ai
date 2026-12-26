// End-to-end smoke for the sidebar's project and conversation menus: the built app in a throwaway home,
// real clicks, and what is left on disk afterwards.
// Run with: npm run build && node test/sidebarProjects.smoke.mjs
// SMOKE_SHOTS=<dir> also saves screenshots; SMOKE_ENGINE=<path to bin/core-ai-cli of `gradlew :core-ai-cli:installDist`>
// runs a real engine instead of the scripted one.
import assert from 'node:assert/strict';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { sleep, until } from './fixtures/desktopApp.mjs';
import { openSidebar } from './fixtures/sidebarApp.mjs';

const date = new Date(Date.now() - 74 * 86_400_000);
const day = `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
const oldDefault = `.core-ai/workspaces/${day}`;
const old = `default (${day})`;
const alpha = (...numbers) => numbers.map((number) => `alpha talk ${number}`);

const app = await openSidebar({
  projects: {
    [oldDefault]: [],
    alpha: Array.from({ length: 14 }, (_, index) => `alpha talk ${index + 1}`),
    beta: ['beta first', 'beta second', 'beta third'],
    gamma: ['gamma first', 'gamma second', 'gamma third'],
    empty: [],
  },
  open: oldDefault,
  tasks: [{ id: 'task', name: 'Nightly', sessionId: 'gamma-first', workspace: 'gamma' }],
});
const { at, clickRow, confirms, failures, heading, projectMenu, projects, realEngine, rowsOf, run, sessionFile, sessionMenu, settings, settles, shot, text, toastText } = app;
const pins = () => text('.pinned-row .project-session-title');
const archiveLabel = () => text('.archived-group .project-folder-name');

try {
  await settles(projects, [old, 'alpha', 'beta', 'gamma', 'default'], 'the project list');
  await shot('1-start');

  // --- the reported case: an empty project from an earlier day, opened last
  assert.equal(await projectMenu('default'), null, 'today’s default is always listed, so it has no menu');
  assert.deepEqual(await projectMenu(old), ['Pin project', 'Remove from list']);
  await shot('2-project-menu');
  await run('window.__refuse = true; undefined');
  await projectMenu(old, 'Remove from list');
  await sleep(200);
  assert.deepEqual(await projects(), [old, 'alpha', 'beta', 'gamma', 'default'], 'refusing the question keeps the project');
  await run('window.__refuse = false; undefined');
  await confirms();
  await projectMenu(old, 'Remove from list');
  await settles(projects, ['alpha', 'beta', 'gamma', 'default'], 'the list without the old default');
  const [question] = await confirms();
  assert.ok(question.includes(at(oldDefault)) && question.includes('Nothing is deleted'), question);
  await shot('3-removed');
  await run("document.querySelector('.toast-action').click()");
  await settles(projects, [old, 'alpha', 'beta', 'gamma', 'default'], 'Undo opens the project again');
  await projectMenu(old, 'Remove from list');
  await settles(projects, ['alpha', 'beta', 'gamma', 'default'], 'the list without the old default');
  assert.ok(existsSync(at(oldDefault)), 'the folder stays on disk');
  const stored = await settings();
  assert.ok(!stored.workspaces.includes(at(oldDefault)) && stored.lastWorkspace === undefined, 'it is not opened again at the next start');
  assert.deepEqual(await run("[...document.querySelectorAll('.workspace-select option')].map((option) => option.textContent)"),
    ['default', 'alpha', 'beta', 'gamma', 'empty', '＋ Choose folder…']);

  // --- the menu by keyboard
  const press = (key) => run(`(document.activeElement ?? document.body).dispatchEvent(new KeyboardEvent('keydown', { key: '${key}', bubbles: true, cancelable: true }))`);
  const focused = () => run("document.activeElement.innerText.trim() || document.activeElement.title");
  await projectMenu('beta');
  assert.equal(await focused(), 'Pin project');
  await press('ArrowDown');
  assert.equal(await focused(), 'Remove from list');
  await press('ArrowDown');
  assert.equal(await focused(), 'Pin project');
  await press('Escape');
  assert.equal(await focused(), 'Project actions');
  assert.equal(await run("document.querySelectorAll('.session-menu').length"), 0);
  await projectMenu('beta');
  await run(`document.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', code: 'KeyK', bubbles: true, metaKey: ${process.platform === 'darwin'}, ctrlKey: ${process.platform !== 'darwin'} }))`);
  await until(() => run("Boolean(document.querySelector('.cmdk-input'))"), 'the command palette');
  assert.equal(await run("document.querySelectorAll('.session-menu').length"), 0, 'the palette does not share its keys with a menu');
  await press('Escape');
  await until(() => run("!document.querySelector('.cmdk-input')"), 'the palette to close');

  // --- pinning
  await projectMenu('beta', 'Pin project');
  await settles(projects, ['beta', 'alpha', 'gamma', 'default'], 'beta on top');
  assert.deepEqual((await settings()).pinnedWorkspaces, [at('beta')]);

  // --- conversations of a project that is not open
  assert.deepEqual(await sessionMenu('beta second', 'Archive'), ['Pin', 'Rename', 'Archive', 'Delete']);
  await settles(() => rowsOf('beta'), ['beta third', 'beta first'], 'beta without the archived conversation');
  await settles(archiveLabel, ['Archived · 1'], 'the archive');
  await sessionMenu('beta third', 'Pin');
  await settles(pins, ['beta third'], 'the pinned conversation');
  await app.rename('beta third', 'beta renamed');
  await settles(() => rowsOf('beta'), ['beta renamed', 'beta first'], 'the new title');
  await settles(pins, ['beta renamed'], 'the new title of the pin');
  await until(() => JSON.parse(readFileSync(path.join(app.sessionsBase, 'beta', 'titles.json'), 'utf8'))['beta-third'] === 'beta renamed', 'the title on disk');
  await confirms();
  await sessionMenu('beta renamed', 'Delete');
  await settles(() => rowsOf('beta'), ['beta first'], 'beta without the deleted conversation');
  assert.deepEqual(await pins(), [], 'a deleted conversation loses its pin');
  assert.ok((await confirms())[0].includes('beta renamed'));
  assert.ok(!existsSync(sessionFile('beta', 'beta third')), 'deleting removes the transcript');
  assert.ok(existsSync(sessionFile('beta', 'beta second')), 'archiving does not');

  // --- a project does not leave the list with its last conversation
  await projectMenu('beta', 'Unpin project');
  await settles(projects, ['alpha', 'beta', 'gamma', 'default'], 'beta in its old place');
  await sessionMenu('beta first', 'Archive');
  await settles(() => rowsOf('beta'), [], 'beta without conversations');
  assert.ok((await text('.project-empty-hint')).includes('All conversations are archived'));

  // --- the open project: archiving must not hide older conversations behind the engine's pages
  await clickRow('.session-sub-item', 'alpha talk 14');
  await settles(heading, 'alpha talk 14', 'the conversation');
  await until(async () => (await rowsOf('alpha')).length === 5, 'the first rows of alpha');
  await sessionMenu('alpha talk 13', 'Pin');
  await settles(pins, ['alpha talk 13'], 'the pinned conversation');
  for (const title of alpha(14, 13, 12, 11, 10, 9)) {
    await until(async () => (await rowsOf('alpha')).includes(title), title);
    await sessionMenu(title, 'Archive');
    await until(async () => !(await rowsOf('alpha')).includes(title), `${title} to leave the list`);
  }
  await settles(archiveLabel, ['Archived · 8'], 'eight archived conversations');
  await settles(heading, '', 'archiving the open conversation shows a blank one');
  assert.deepEqual(await pins(), [], 'an archived conversation loses its pin');
  assert.deepEqual(await rowsOf('alpha'), alpha(8, 7, 6, 5, 4));
  await until(async () => (await text('.project-show-more')).includes('Show more'), 'the rest behind Show more');
  await clickRow('.project-show-more', 'Show more');
  await settles(() => rowsOf('alpha'), alpha(8, 7, 6, 5, 4, 3, 2, 1), 'every other conversation');

  // --- the archive
  await run("document.querySelector('.archived-group .project-folder-row').click()");
  await settles(() => rowsOf('Archived'), [...alpha(9, 10, 11, 12, 13, 14), 'beta first', 'beta second'], 'latest archived first');
  await shot('4-archive');
  assert.deepEqual(await sessionMenu('alpha talk 12', 'Restore'), ['Restore', 'Delete']);
  await settles(() => rowsOf('alpha'), alpha(12, 8, 7, 6, 5, 4, 3, 2, 1), 'the restored conversation in its place');
  await sessionMenu('beta second', 'Delete');
  await settles(() => rowsOf('Archived'), [...alpha(9, 10, 11, 13, 14), 'beta first'], 'an archived conversation can be deleted');
  assert.ok(!existsSync(sessionFile('beta', 'beta second')));
  await clickRow('.archived-group .session-sub-item', 'alpha talk 14');
  await settles(heading, 'alpha talk 14', 'an archived conversation opens under its own title');
  assert.ok((await rowsOf('Archived')).includes('alpha talk 14'), 'reading does not restore it');

  // --- the search reaches archived conversations too
  const search = (query) => run(`(() => {
    const input = document.querySelector('.sidebar-search-input');
    input.value = ${JSON.stringify(query)};
    input.dispatchEvent(new Event('input', { bubbles: true }));
  })()`);
  await run("document.querySelector('.section-icon-btn[title=\"Filter conversations\"]').click()");
  await search('talk 1');
  await settles(() => rowsOf('alpha'), alpha(12, 1), 'matching conversations');
  assert.deepEqual(await rowsOf('Archived'), alpha(10, 11, 13, 14));
  await search('');

  // --- removing a project with a scheduled task, a pinned and an archived conversation
  await sessionMenu('gamma second', 'Pin');
  await settles(pins, ['gamma second'], 'a pin from a project that is not open');
  await sessionMenu('gamma third', 'Archive');
  await settles(() => rowsOf('gamma'), ['gamma second', 'gamma first'], 'gamma without the archived conversation');
  await confirms();
  await projectMenu('gamma', 'Remove from list');
  await settles(projects, ['alpha', 'beta', 'default'], 'the list without gamma');
  assert.ok((await confirms())[0].includes('Its scheduled task stays on'));
  writeFileSync(at('.core-ai/schedules.json'), readFileSync(at('.core-ai/schedules.json'), 'utf8').replace('"enabled":true', '"enabled":false'));
  await run("document.querySelector('.toast-action').click()");
  await settles(projects, ['alpha', 'beta', 'gamma', 'default'], 'gamma after Undo');
  await run('window.__refuse = true; undefined');
  await projectMenu('gamma', 'Remove from list');
  const [askedAgain] = await until(async () => { const asked = await confirms(); return asked.length ? asked : null; }, 'the question');
  assert.ok(!askedAgain.includes('scheduled task'), 'a task that was turned off is not mentioned');
  await run('window.__refuse = false; undefined');
  await projectMenu('gamma', 'Remove from list');
  await settles(projects, ['alpha', 'beta', 'default'], 'the list without gamma');
  assert.deepEqual(await pins(), [], 'its pins wait for it');
  assert.ok(!(await rowsOf('Archived')).includes('gamma third'), 'and so does its part of the archive');
  assert.ok(existsSync(sessionFile('gamma', 'gamma second')));

  if (!realEngine) {
    // --- its scheduled task can still be opened, which brings the whole project back
    await run("window.dispatchEvent(new CustomEvent('coreai-nav-go', { detail: 'schedules' }))");
    await until(() => run("Boolean(document.querySelector('.schedule-table tbody tr'))"), 'the scheduled task');
    await run("document.querySelector('.schedule-table tbody tr').click()");
    await until(() => run("Boolean(document.querySelector('.schedule-drawer'))"), 'its details');
    await clickRow('.schedule-actions .btn', 'Open session');
    await settles(projects, ['gamma', 'alpha', 'beta', 'default'], 'gamma is back');
    await settles(() => rowsOf('gamma'), ['gamma second', 'gamma first'], 'its conversations');
    await settles(pins, ['gamma second'], 'its pin');
    assert.ok((await rowsOf('Archived')).includes('gamma third'), 'its archived conversation');

    // --- work keeps a conversation, and its project, in sight
    await clickRow('.archived-group .session-sub-item', 'alpha talk 14');
    await settles(heading, 'alpha talk 14', 'the archived conversation');
    await until(async () => (await run("document.querySelector('.model-select')?.selectedOptions[0]?.textContent ?? ''")).includes('mock'), 'the model');
    await run(`(() => {
      const input = document.querySelector('#content .chat textarea');
      input.focus();
      input.value = 'please wait';
      input.dispatchEvent(new Event('input', { bubbles: true }));
      input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    })()`);
    await settles(async () => (await rowsOf('alpha'))[0], 'alpha talk 14', 'a conversation that works again leaves the archive');
    await sessionMenu('alpha talk 14', 'Archive');
    await settles(toastText, 'Could not archive “alpha talk 14”: it is still working. Stop it or wait until it is done', 'the reason it stays');
    assert.equal((await rowsOf('alpha'))[0], 'alpha talk 14');
    await projectMenu('alpha', 'Remove from list');
    await settles(toastText, 'Could not remove “alpha”: “alpha talk 14” is still working. Stop it or wait until it is done', 'the reason the project stays');
    assert.ok((await projects()).includes('alpha'));
  }

  assert.deepEqual(failures, []);
  console.log('sidebar projects smoke passed');
} finally {
  await app.close();
}

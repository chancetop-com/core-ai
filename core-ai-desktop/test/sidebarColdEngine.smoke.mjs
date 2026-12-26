// End-to-end smoke for the sidebar while an engine takes seconds to start, and for a project with a long list: what
// the user did must show at once and stay, and nothing that arrives late may undo it or land in another project.
// Run with: npm run build && node test/sidebarColdEngine.smoke.mjs
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { sleep, until } from './fixtures/desktopApp.mjs';
import { openSidebar } from './fixtures/sidebarApp.mjs';

const app = await openSidebar({
  projects: { first: [], alpha: ['alpha one', 'alpha two', 'alpha three'], beta: ['beta one', 'beta two'], gamma: ['gamma one', 'gamma two'], delta: ['delta one', 'delta two'], long: Array.from({ length: 30 }, (_, index) => `long ${index + 1}`), late: ['late one'] },
  open: 'first',
  slow: { first: 2_000, alpha: 2_500, beta: 6_000, gamma: 2_500, delta: 2_500, late: 3_000 },
  scripted: true,
});
const { clickRow, failures, projectMenu, projects, rowsOf, run, say, sessionFile, sessionMenu, settles, toastText } = app;

/** Takes samples until `ms` have passed and fails on the first one that is not as expected. */
async function holds(probe, expected, ms, what) {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(100)) assert.deepEqual(await probe(), expected, what);
}

try {
  // --- removing the open project before its engine is up
  await settles(projects, ['first', 'alpha', 'beta', 'gamma', 'delta', 'long', 'late'], 'the project list');
  await projectMenu('first', 'Remove from list');
  await settles(projects, ['alpha', 'beta', 'gamma', 'delta', 'long', 'late', 'default'], 'the list without it');
  await holds(toastText, 'Removed “first” from the listUndo', 3_000, 'the late engine does not talk over the confirmation');

  // --- a rename and a deletion in projects that are not open
  await app.rename('gamma two', 'gamma renamed');
  await sessionMenu('delta two', 'Delete');
  await until(() => run("document.querySelector('.session-sub-row.deleting')?.innerText.trim() === 'delta two'"), 'the row that is being deleted', 1_000);
  assert.equal(await sessionMenu('delta two'), null, 'it offers no second deletion');
  await projectMenu('gamma', 'Pin project');
  await settles(projects, ['gamma', 'alpha', 'beta', 'delta', 'long', 'late', 'default'], 'a change in between');
  await sessionMenu('gamma renamed', 'Archive');
  await run("document.querySelector('.archived-group .project-folder-row').click()");
  await holds(() => rowsOf('Archived'), ['gamma renamed'], 3_000, 'the new title stays on, also in the archive');
  await settles(() => rowsOf('delta'), ['delta one'], 'the deletion');
  assert.ok(!existsSync(sessionFile('delta', 'delta two')));

  // --- archiving in a project whose engine is starting, then switching to one that starts even later
  await clickRow('.session-sub-item', 'alpha two');
  await sessionMenu('alpha three', 'Archive');
  await settles(() => rowsOf('alpha'), ['alpha two', 'alpha one'], 'the archived conversation');
  await clickRow('.session-sub-item', 'beta two');
  await settles(() => run("document.querySelector('.project-group.current .project-folder-name').textContent"), 'beta', 'the other project');
  await holds(() => rowsOf('beta'), ['beta two', 'beta one'], 7_000, 'no conversations of alpha under beta');
  assert.deepEqual(await rowsOf('alpha'), ['alpha two', 'alpha one']);

  // --- tidying up far down a long list keeps the place, and a restored conversation can be seen
  const long = (from, to, without = []) => Array.from({ length: from - to + 1 }, (_, index) => from - index).filter((number) => !without.includes(number)).map((number) => `long ${number}`);
  await clickRow('.session-sub-item', 'long 30');
  await until(async () => (await app.text('.project-group.current .project-show-more')).includes('Show more'), 'Show more');
  await clickRow('.project-group.current .project-show-more', 'Show more');
  for (const loaded of [20, 30]) {
    await until(async () => (await app.text('.project-group.current .project-show-more')).includes('Load more…'), 'Load more');
    await clickRow('.project-group.current .project-show-more', 'Load more…');
    await until(async () => (await rowsOf('long')).length >= loaded, `${loaded} rows`);
  }
  await sessionMenu('long 3', 'Archive');
  await settles(() => rowsOf('long'), long(30, 1, [3]), 'only the archived conversation leaves');
  await holds(() => rowsOf('long'), long(30, 1, [3]), 500, 'and the list stays as long as it was');
  await clickRow('.session-sub-item', 'beta one');
  await settles(() => run("document.querySelector('.project-group.current .project-folder-name').textContent"), 'beta', 'another project');
  await sessionMenu('long 3', 'Restore');
  await settles(async () => (await rowsOf('long')).includes('long 3') || (await clickRow('.project-show-more', 'Show more'), false), true, 'the restored conversation, older than the others shown');

  // --- in the open project it waits at the end of the list for its page
  await clickRow('.session-sub-item', 'long 30');
  await settles(async () => (await rowsOf('long')).length < 15, true, 'the first page');
  await run(`window.coreai.sessionArchive(${JSON.stringify(app.at('long'))}, 'long-2', true)`);
  await run("document.querySelector('.section-icon-btn[title=\"Reload session list\"]').click()");
  await settles(async () => (await rowsOf('Archived'))[0], 'long 2', 'the archived conversation');
  await sessionMenu('long 2', 'Restore');
  await settles(async () => (await rowsOf('long')).at(-1), 'long 2', 'the restored conversation at the end');
  for (let rows = (await rowsOf('long')).length; rows < 30;) {
    await clickRow('.project-group.current .project-show-more', 'Load more…');
    await until(async () => (await rowsOf('long')).length > rows, 'more rows');
    rows = (await rowsOf('long')).length;
    assert.deepEqual(await rowsOf('long'), rows < 30 ? [...long(30, 32 - rows), 'long 2'] : long(30, 1), 'newest first');
  }

  // --- the first conversation of the day keeps today's default listed, also when the user leaves before it is done
  assert.ok(!(await projects()).includes('default'), 'today’s default is empty and not open');
  await run("(() => { const box = document.querySelector('.workspace-select'); box.value = 'default'; box.dispatchEvent(new Event('change')); })()");
  await settles(async () => (await projects()).at(-1), 'default', 'today’s default while the user is in it');
  await until(async () => (await run("document.querySelector('.model-select')?.selectedOptions[0]?.textContent ?? ''")).includes('mock'), 'the model');
  await say('please wait');
  await settles(() => rowsOf('default'), ['please wait'], 'its first conversation');
  await clickRow('.session-sub-item', 'late one');
  await settles(() => run("document.querySelector('.project-group.current .project-folder-name').textContent"), 'late', 'a project that starts late');
  await holds(() => rowsOf('default'), ['please wait'], 4_000, 'the conversation the user left stays in sight');

  assert.deepEqual(failures, []);
  console.log('sidebar cold engine smoke passed');
} finally {
  await app.close();
}

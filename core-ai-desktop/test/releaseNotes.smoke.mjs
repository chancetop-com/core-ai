// End-to-end smoke for the release notes: an updated app announces what changed once, keeps it out of
// the way of the chat, and lists the history in Settings.
// Run with: npm run build && node test/releaseNotes.smoke.mjs
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { build } from 'esbuild';
import { launch, sleep, throwawayHome, until } from './fixtures/desktopApp.mjs';
import { readChangelog } from '../scripts/changelog.mjs';

const releases = readChangelog();
const version = readFileSync(new URL('../VERSION', import.meta.url), 'utf8').trim();
const newest = releases.findIndex((entry) => entry.version === version);
const seen = releases[newest + 3].version;
const announced = releases.slice(newest, newest + 3).map((entry) => `v${entry.version} · ${entry.date}`);

const home = throwawayHome();
const seenVersion = () => JSON.parse(readFileSync(path.join(home, 'user-data', 'settings.json'), 'utf8')).releaseNotesSeenVersion;
const { run, send, text, click, shot, resize, failures, close } = await launch({ home, settings: { releaseNotesSeenVersion: seen } });
const card = '.update-card[data-kind="whats-new"]';
const cardIsClear = () => run(`(() => {
  const card = document.querySelector('${card}').getBoundingClientRect();
  const others = [...document.querySelectorAll('#main .composer, #main .empty-starters > *')].map((node) => node.getBoundingClientRect());
  return card.top >= 0 && card.bottom <= innerHeight && card.right <= innerWidth
    && others.every((other) => !other.height || card.bottom <= other.top || card.top >= other.bottom || card.left >= other.right);
})()`);
const escape = async () => {
  for (const type of ['rawKeyDown', 'keyUp']) await send('Input.dispatchKeyEvent', { type, key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27 });
};

try {
  await until(async () => (await text(card)).length, 'the card after an update');
  assert.deepEqual(await text(`${card} .update-card-title`), [`What’s new in v${version}`]);
  assert.deepEqual(await text(`${card} .release-notes-version`), announced, 'every skipped version is listed');
  assert.ok(await run(`document.querySelectorAll('${card} li strong').length > 0`), 'the notes are rendered markdown');
  await shot('whats-new-card');
  // The composer is centered on an empty chat and docked after the first message, when the greeting goes.
  for (const [width, height] of [[1440, 860], [1100, 700]]) {
    await resize(width, height);
    await until(cardIsClear, `the card to stay off the centered composer at ${width}x${height}`, 3_000);
  }
  await shot('whats-new-card-small');
  await resize(1440, 860);
  await run("document.querySelector('.hero-blank').remove()");
  await until(async () => await cardIsClear() && await run("document.querySelector('#main .composer').getBoundingClientRect().bottom > innerHeight - 48"),
    'the card to rise above the docked composer', 3_000);
  await shot('whats-new-card-docked');
  assert.equal(seenVersion(), seen, 'showing the card does not mark it as read');

  await click(`${card} .update-card-notes`, 'All changes');
  await until(async () => (await text('.release-history summary')).length === releases.length, 'the history in Settings');
  assert.equal((await text('.release-history .release-notes-body')).length, 1, 'only the newest release is open');
  assert.deepEqual(await text('.update-card'), []);
  await until(() => seenVersion() === version, 'the notes to be marked as read');
  await shot('whats-new-history');

  await escape();
  await until(async () => (await text('#content .chat .composer')).length, 'the chat');
  await sleep(300);
  assert.deepEqual(await text('.update-card'), [], 'a dismissed card does not come back');

  // A pending update cannot be staged from outside, so its card runs from source inside the app's own page.
  const bundle = await build({
    entryPoints: [fileURLToPath(new URL('../src/renderer/updateCard.ts', import.meta.url))],
    bundle: true, write: false, format: 'iife', globalName: 'updateCard',
  });
  await run(`${bundle.outputFiles[0].text}; window.ui = updateCard.createUpdateUi({
    getRunningSessions: async () => 1, sessionsContinue: () => true, onNotesSeen() {},
    renderMarkdown: (host, text) => { host.textContent = text; },
  }); null`);
  await run("ui.announce([{ version: '9.0.0', date: null, notes: 'installed notes' }])");
  await run(`ui.applyState({ phase: 'downloaded', latestVersion: '9.0.2', installMode: 'install', releaseUrl: 'https://example.test',
    releaseNotes: [{ version: '9.0.2', date: '2026-12-28', notes: 'second' }, { version: '9.0.1', date: '2026-12-27', notes: 'first' }] })`);
  await until(async () => (await text('.update-card-warn')).length, 'the running-session warning');
  assert.deepEqual(await text('.update-card-title'), ['Update v9.0.2 ready'], 'a pending update goes before the notes of the last one');
  assert.deepEqual(await text('.release-notes-body'), ['second', 'first'], 'the card tells what the update brings');
  assert.deepEqual(await text('.update-card-actions button'), ['Restart to update', 'Release notes']);
  await shot('update-ready-card');
  await run('ui.closeCard()');
  await until(async () => (await text('.update-card-title'))[0] === 'What’s new in v9.0.0', 'the notes to return once the update is minimized');
  assert.deepEqual(failures, []);
  console.log('release notes smoke passed');
} finally {
  await close();
}

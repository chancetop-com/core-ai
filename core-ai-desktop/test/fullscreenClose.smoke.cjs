// macOS smoke for closing to the tray from fullscreen: hiding a fullscreen window strands the user
// on its empty, black Space. Drives a real window through the parker and verifies it ends up hidden
// AND out of fullscreen, also when the close or a reopen lands in the middle of the animation.
// Takes over the screen for a few seconds.
// Run with: npm run build && ./node_modules/.bin/electron test/fullscreenClose.smoke.cjs
const { app, BrowserWindow } = require('electron');
const assert = require('node:assert/strict');
const { mkdtempSync } = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { WindowParker } = require('../dist/test/windowParker.js');

app.setPath('userData', mkdtempSync(path.join(os.tmpdir(), 'coreai-fullscreen-close-')));
// Each scenario destroys its window; without this the default handler quits after the first one.
app.on('window-all-closed', () => undefined);
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
const SETTLE_MS = 2_500;

async function scenario(name, drive, expected) {
  const parker = new WindowParker();
  const win = new BrowserWindow({ width: 900, height: 600, titleBarStyle: 'hiddenInset', backgroundColor: '#224466' });
  win.on('close', (event) => { event.preventDefault(); parker.park(win); });
  await sleep(400);
  await drive(win, parker);
  await sleep(SETTLE_MS);
  const actual = { visible: win.isVisible(), fullScreen: win.isFullScreen() };
  win.destroy();
  assert.deepEqual(actual, expected, name);
  console.log(`ok - ${name}`);
}

async function enterFullScreen(win) {
  const entered = new Promise((resolve) => { win.once('enter-full-screen', resolve); });
  win.setFullScreen(true);
  await entered;
  await sleep(300);
}

app.whenReady().then(async () => {
  if (process.platform !== 'darwin') {
    console.log('skipped: macOS only');
    return;
  }
  const parked = { visible: false, fullScreen: false };
  await scenario('close from fullscreen', async (win) => { await enterFullScreen(win); win.close(); }, parked);
  await scenario('close while entering fullscreen', async (win) => { win.setFullScreen(true); await sleep(150); win.close(); }, parked);
  await scenario('close while leaving fullscreen', async (win) => {
    await enterFullScreen(win);
    win.setFullScreen(false);
    await sleep(150);
    win.close();
  }, parked);
  await scenario('reopen before the window left fullscreen', async (win, parker) => {
    await enterFullScreen(win);
    win.close();
    await sleep(100);
    parker.cancel();
    win.show();
  }, { visible: true, fullScreen: false });
  console.log('fullscreen close smoke passed');
}).then(() => app.exit(0), (error) => {
  console.error(error);
  app.exit(1);
});

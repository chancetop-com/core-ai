// Closing to the tray: a macOS fullscreen window must leave its Space before it is hidden.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import parkerModule from '../dist/test/windowParker.js';

const { WindowParker } = parkerModule;

class FakeWindow extends EventEmitter {
  calls = [];
  destroyed = false;

  constructor(fullScreen) {
    super();
    this.fullScreen = fullScreen;
  }

  hide() { this.calls.push('hide'); }
  isDestroyed() { return this.destroyed; }
  isFullScreen() { return this.fullScreen; }
  setFullScreen(flag) { this.calls.push(`setFullScreen:${flag}`); }
  finishLeaving() {
    this.fullScreen = false;
    this.emit('leave-full-screen');
  }
}

test('a normal window is hidden at once', () => {
  const win = new FakeWindow(false);
  new WindowParker('darwin').park(win);
  assert.deepEqual(win.calls, ['hide']);
});

test('a macOS fullscreen window is hidden only after it left fullscreen', () => {
  const win = new FakeWindow(true);
  new WindowParker('darwin').park(win);
  assert.deepEqual(win.calls, ['setFullScreen:false']);
  win.finishLeaving();
  assert.deepEqual(win.calls, ['setFullScreen:false', 'hide']);
});

test('other platforms hide a fullscreen window directly', () => {
  const win = new FakeWindow(true);
  new WindowParker('win32').park(win);
  assert.deepEqual(win.calls, ['hide']);
});

test('closing twice during the transition hides once', () => {
  const win = new FakeWindow(true);
  const parker = new WindowParker('darwin');
  parker.park(win);
  parker.park(win);
  win.finishLeaving();
  assert.deepEqual(win.calls, ['setFullScreen:false', 'hide']);
});

test('reopening during the transition keeps the window, and a later close still works', () => {
  const win = new FakeWindow(true);
  const parker = new WindowParker('darwin');
  parker.park(win);
  parker.cancel();
  win.finishLeaving();
  assert.deepEqual(win.calls, ['setFullScreen:false']);
  parker.park(win);
  assert.deepEqual(win.calls, ['setFullScreen:false', 'hide']);
});

test('a window destroyed during the transition is left alone', () => {
  const win = new FakeWindow(true);
  new WindowParker('darwin').park(win);
  win.destroyed = true;
  win.finishLeaving();
  assert.deepEqual(win.calls, ['setFullScreen:false']);
});

// Chat background staging: copy the picked image into the user-data store under a unique safe
// name, validate extension/size, and only remove files that match the staged naming pattern.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, truncateSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import store from '../dist/test/chatBackgroundStore.js';
import shared from '../dist/test/chatBackground.js';

const { stageChatBackground, removeChatBackground, chatBackgroundContentType, MAX_CHAT_BACKGROUND_BYTES } = store;
const { isChatBackgroundFile } = shared;

function workspace() {
  const root = mkdtempSync(path.join(os.tmpdir(), 'coreai-chat-bg-'));
  const sources = path.join(root, 'sources');
  const dir = path.join(root, 'chat-background');
  mkdirSync(sources, { recursive: true });
  return { root, sources, dir };
}

test('staging copies the image into the store with a safe unique name', () => {
  const { sources, dir } = workspace();
  const source = path.join(sources, 'Sunset Beach.JPG');
  writeFileSync(source, 'jpeg-bytes');
  const first = stageChatBackground(source, dir);
  assert.equal(isChatBackgroundFile(first.image), true);
  assert.match(first.image, /^chat-background-\d+\.jpg$/);
  assert.equal(first.name, 'Sunset Beach.JPG');
  assert.equal(readFileSync(path.join(dir, first.image), 'utf8'), 'jpeg-bytes');

  const second = stageChatBackground(source, dir);
  assert.notEqual(second.image, first.image, 'a replacement never reuses the old URL');
  assert.equal(readFileSync(path.join(dir, second.image), 'utf8'), 'jpeg-bytes');
  assert.equal(chatBackgroundContentType(first.image), 'image/jpeg');
  assert.equal(chatBackgroundContentType('chat-background-1.webp'), 'image/webp');
  assert.equal(chatBackgroundContentType('chat-background-1.avif'), 'image/avif');
});

test('staging rejects non-image, empty, missing and oversized files', () => {
  const { sources, dir } = workspace();
  const text = path.join(sources, 'note.txt');
  writeFileSync(text, 'hello');
  assert.throws(() => stageChatBackground(text, dir), /PNG, JPEG, GIF, WebP, BMP or AVIF/);

  const empty = path.join(sources, 'empty.png');
  writeFileSync(empty, '');
  assert.throws(() => stageChatBackground(empty, dir), /empty/);

  assert.throws(() => stageChatBackground(path.join(sources, 'missing.png'), dir), /ENOENT/);

  const huge = path.join(sources, 'huge.png');
  writeFileSync(huge, 'x');
  truncateSync(huge, MAX_CHAT_BACKGROUND_BYTES + 1);
  assert.throws(() => stageChatBackground(huge, dir), /too large/);
});

test('removal deletes only staged background files inside the store', () => {
  const { root, sources, dir } = workspace();
  mkdirSync(dir, { recursive: true });
  const source = path.join(sources, 'wall.png');
  writeFileSync(source, 'png-bytes');
  const staged = stageChatBackground(source, dir);
  removeChatBackground(staged.image, dir);
  assert.equal(existsSync(path.join(dir, staged.image)), false);

  const keep = path.join(dir, 'keep.txt');
  writeFileSync(keep, 'keep');
  removeChatBackground('keep.txt', dir);
  assert.equal(existsSync(keep), true, 'non-background files are never removed');
  const outside = path.join(root, 'outside.png');
  writeFileSync(outside, 'outside');
  removeChatBackground('../outside.png', dir);
  assert.equal(existsSync(outside), true, 'path traversal is rejected');
});

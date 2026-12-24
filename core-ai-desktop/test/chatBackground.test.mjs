// Chat background helpers: opacity bounds and defaults, one-time default migration, stored file
// shape and the coreai-bg:// URL the CSS uses.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import chatBackground from '../dist/test/chatBackground.js';

const {
  DEFAULT_CHAT_BACKGROUND_OPACITY,
  DEFAULT_CHAT_MESSAGE_OPACITY,
  CHAT_BACKGROUND_DEFAULTS_VERSION,
  normalizeChatBackgroundOpacity,
  normalizeChatMessageOpacity,
  migrateChatBackgroundDefaults,
  isChatBackgroundFile,
  chatBackgroundUrl,
  chatBackgroundImageValue,
} = chatBackground;

test('image and message opacity are integer percentages with their own defaults', () => {
  assert.equal(DEFAULT_CHAT_BACKGROUND_OPACITY, 60);
  assert.equal(DEFAULT_CHAT_MESSAGE_OPACITY, 80);
  assert.equal(normalizeChatBackgroundOpacity(undefined), 60);
  assert.equal(normalizeChatBackgroundOpacity(null), 60);
  assert.equal(normalizeChatBackgroundOpacity(Number.NaN), 60);
  assert.equal(normalizeChatBackgroundOpacity('40'), 60);
  assert.equal(normalizeChatBackgroundOpacity(0), 0);
  assert.equal(normalizeChatBackgroundOpacity(100), 100);
  assert.equal(normalizeChatBackgroundOpacity(42.6), 43);
  assert.equal(normalizeChatBackgroundOpacity(150), 100);
  assert.equal(normalizeChatBackgroundOpacity(-5), 0);
  assert.equal(normalizeChatMessageOpacity(undefined), 80);
  assert.equal(normalizeChatMessageOpacity(null), 80);
  assert.equal(normalizeChatMessageOpacity('40'), 80);
  assert.equal(normalizeChatMessageOpacity(0), 0);
  assert.equal(normalizeChatMessageOpacity(100), 100);
  assert.equal(normalizeChatMessageOpacity(64.4), 64);
  assert.equal(normalizeChatMessageOpacity(200), 100);
  assert.equal(normalizeChatMessageOpacity(-1), 0);
});

test('the 0.1.119 image-opacity default moves to 60% once, without overwriting custom values', () => {
  assert.equal(CHAT_BACKGROUND_DEFAULTS_VERSION, 2);
  const untouched = { chatBackgroundOpacity: 25 };
  migrateChatBackgroundDefaults(untouched);
  assert.equal(untouched.chatBackgroundOpacity, 60);
  assert.equal(untouched.chatBackgroundDefaultsVersion, 2);

  const missing = {};
  migrateChatBackgroundDefaults(missing);
  assert.equal(missing.chatBackgroundOpacity, undefined);
  assert.equal(missing.chatBackgroundDefaultsVersion, 2);

  const custom = { chatBackgroundOpacity: 72 };
  migrateChatBackgroundDefaults(custom);
  assert.equal(custom.chatBackgroundOpacity, 72);
  assert.equal(custom.chatBackgroundDefaultsVersion, 2);

  const current = { chatBackgroundOpacity: 25, chatBackgroundDefaultsVersion: 2 };
  migrateChatBackgroundDefaults(current);
  assert.equal(current.chatBackgroundOpacity, 25, 'a deliberate 25% after migration is kept');
  assert.equal(current.chatBackgroundDefaultsVersion, 2);
});

test('only staged chat-background file names are accepted', () => {
  for (const name of [
    'chat-background-1700000000000.png',
    'chat-background-1700000000000.jpg',
    'chat-background-1700000000000.jpeg',
    'chat-background-1700000000000.gif',
    'chat-background-1700000000000.webp',
    'chat-background-1700000000000.bmp',
    'chat-background-1700000000000.avif',
  ]) {
    assert.equal(isChatBackgroundFile(name), true, name);
  }
  for (const name of [
    null,
    undefined,
    42,
    '',
    'chat-background-.png',
    'chat-background-1.svg',
    'chat-background-1.png.exe',
    '../chat-background-1.png',
    'chat-background-1/../../secret.png',
    'C:\\temp\\chat-background-1.png',
    'other-1.png',
  ]) {
    assert.equal(isChatBackgroundFile(name), false, String(name));
  }
});

test('CSS image value points at the coreai-bg scheme and stays none without an image', () => {
  assert.equal(chatBackgroundUrl('chat-background-123.webp'), 'coreai-bg://chat/chat-background-123.webp');
  assert.equal(chatBackgroundUrl(''), null);
  assert.equal(chatBackgroundUrl('../x.png'), null);
  assert.equal(chatBackgroundImageValue('chat-background-123.webp'), 'url("coreai-bg://chat/chat-background-123.webp")');
  assert.equal(chatBackgroundImageValue(null), 'none');
  assert.equal(chatBackgroundImageValue('bad'), 'none');
});

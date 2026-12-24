// Chat background helpers: opacity bounds, stored file shape, and the coreai-bg:// URL the CSS uses.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import chatBackground from '../dist/test/chatBackground.js';

const {
  DEFAULT_CHAT_BACKGROUND_OPACITY,
  normalizeChatBackgroundOpacity,
  isChatBackgroundFile,
  chatBackgroundUrl,
  chatBackgroundImageValue,
} = chatBackground;

test('opacity is an integer percentage, falling back to the default for missing input', () => {
  assert.equal(DEFAULT_CHAT_BACKGROUND_OPACITY, 25);
  assert.equal(normalizeChatBackgroundOpacity(undefined), 25);
  assert.equal(normalizeChatBackgroundOpacity(null), 25);
  assert.equal(normalizeChatBackgroundOpacity(Number.NaN), 25);
  assert.equal(normalizeChatBackgroundOpacity('40'), 25);
  assert.equal(normalizeChatBackgroundOpacity(0), 0);
  assert.equal(normalizeChatBackgroundOpacity(100), 100);
  assert.equal(normalizeChatBackgroundOpacity(42.6), 43);
  assert.equal(normalizeChatBackgroundOpacity(150), 100);
  assert.equal(normalizeChatBackgroundOpacity(-5), 0);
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

import { test } from 'node:test';
import assert from 'node:assert/strict';
import christmas from '../dist/test/christmas.js';

const {
  hasChristmasKeyword,
  isChristmasSeason,
  normalizeChristmasPreference,
  resolveChristmasEnabled,
} = christmas;

test('isChristmasSeason spans Dec 15 through Jan 3', () => {
  assert.equal(isChristmasSeason(new Date(2026, 11, 14)), false);
  assert.equal(isChristmasSeason(new Date(2026, 11, 15)), true);
  assert.equal(isChristmasSeason(new Date(2026, 11, 25)), true);
  assert.equal(isChristmasSeason(new Date(2027, 0, 3)), true);
  assert.equal(isChristmasSeason(new Date(2027, 0, 4)), false);
  assert.equal(isChristmasSeason(new Date(2026, 5, 20)), false);
});

test('resolveChristmasEnabled honors explicit on/off override and falls back to season for auto', () => {
  const dec25 = new Date(2026, 11, 25);
  const jul1 = new Date(2026, 6, 1);
  assert.equal(normalizeChristmasPreference('on'), 'on');
  assert.equal(normalizeChristmasPreference('off'), 'off');
  assert.equal(normalizeChristmasPreference('other'), 'auto');
  assert.equal(resolveChristmasEnabled('auto', dec25), true);
  assert.equal(resolveChristmasEnabled('auto', jul1), false);
  assert.equal(resolveChristmasEnabled('off', dec25), false);
  assert.equal(resolveChristmasEnabled('on', jul1), true);
});

test('hasChristmasKeyword detects English, Chinese, and emoji holiday phrases', () => {
  assert.equal(hasChristmasKeyword('Merry Christmas everyone!'), true);
  assert.equal(hasChristmasKeyword('祝大家圣诞快乐'), true);
  assert.equal(hasChristmasKeyword('平安夜好'), true);
  assert.equal(hasChristmasKeyword('Let us celebrate 🎄'), true);
  assert.equal(hasChristmasKeyword('Please review this pull request'), false);
});

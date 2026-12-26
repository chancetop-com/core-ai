import assert from 'node:assert/strict';
import { test } from 'node:test';
import linkTarget from '../dist/test/linkTarget.js';

const { chatLinkTargetFor, normalizeLinkTarget } = linkTarget;

test('links open in the side panel unless the default browser was chosen', () => {
  assert.equal(normalizeLinkTarget('system'), 'system');
  for (const value of ['panel', undefined, null, '', 'elsewhere', true]) assert.equal(normalizeLinkTarget(value), 'panel', String(value));
});

test('a plain click follows the setting', () => {
  for (const preferred of ['panel', 'system']) {
    assert.equal(chatLinkTargetFor({ preferred, panelAvailable: true, modifier: false }), preferred);
  }
});

test('a held modifier key, or a page without the panel, always means the default browser', () => {
  for (const preferred of ['panel', 'system']) {
    assert.equal(chatLinkTargetFor({ preferred, panelAvailable: true, modifier: true }), 'system');
    assert.equal(chatLinkTargetFor({ preferred, panelAvailable: false, modifier: false }), 'system');
  }
});

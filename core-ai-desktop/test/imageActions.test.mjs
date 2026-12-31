import { test } from 'node:test';
import assert from 'node:assert/strict';
import imageActions from '../dist/test/imageActions.js';

const { decodeImageDataUrl, defaultSaveName, saveDialogFiltersFor } = imageActions;

test('decodeImageDataUrl decodes valid image data URLs and rejects invalid or non-image inputs', () => {
  const pngBytes = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  const decoded = decodeImageDataUrl(`data:image/png;base64,${pngBytes.toString('base64')}`);
  assert.ok(decoded);
  assert.equal(decoded.mime, 'image/png');
  assert.equal(decoded.ext, 'png');
  assert.deepEqual(decoded.buffer, pngBytes);

  const jpg = decodeImageDataUrl(`data:image/jpeg;base64,${Buffer.from('abc').toString('base64')}`);
  assert.equal(jpg.ext, 'jpg');

  assert.equal(decodeImageDataUrl('data:text/plain;base64,YWJj'), null);
  assert.equal(decodeImageDataUrl('data:image/png;base64,'), null);
  assert.equal(decodeImageDataUrl('https://example.com/a.png'), null);
});

test('defaultSaveName strips directory traversal and sanitizes invalid filename characters', () => {
  assert.equal(defaultSaveName({ relativePath: 'output/brunch_phone_milktea.png' }), 'brunch_phone_milktea.png');
  assert.equal(defaultSaveName({ defaultName: '../../evil:name?.png' }), 'evil_name_.png');
  assert.equal(defaultSaveName({ defaultName: 'screenshot', fallbackExt: 'png' }), 'screenshot.png');
  assert.equal(defaultSaveName({ defaultName: '..', fallbackExt: 'jpg' }), 'image.jpg');
});

test('saveDialogFiltersFor includes matching extension filter plus All files', () => {
  assert.deepEqual(saveDialogFiltersFor('brunch_phone_milktea.png'), [
    { name: 'PNG file', extensions: ['png'] },
    { name: 'All files', extensions: ['*'] },
  ]);
  assert.deepEqual(saveDialogFiltersFor('README'), [
    { name: 'All files', extensions: ['*'] },
  ]);
});

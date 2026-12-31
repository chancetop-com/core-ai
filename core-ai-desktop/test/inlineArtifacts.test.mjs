import { test } from 'node:test';
import assert from 'node:assert/strict';
import inlineArtifacts from '../dist/test/inlineArtifacts.js';

const {
  dedupeInlineArtifacts,
  extractImageArtifactCandidate,
  isPreviewableImageArtifact,
  isPreviewableVideoArtifact,
  parseArtifactCustomData,
} = inlineArtifacts;

test('parseArtifactCustomData parses valid artifact payloads and ignores internal task outputs', () => {
  const parsed = parseArtifactCustomData(JSON.stringify({
    path: 'output/brunch_phone_milktea.png',
    name: 'brunch_phone_milktea.png',
    kind: 'image',
    size: 482910,
    contentType: 'image/png',
    tool: 'submit_artifacts',
    createdAt: '2026-12-31T07:45:00Z',
  }));
  assert.deepEqual(parsed, {
    path: 'output/brunch_phone_milktea.png',
    name: 'brunch_phone_milktea.png',
    kind: 'image',
    size: 482910,
    contentType: 'image/png',
    createdAt: '2026-12-31T07:45:00Z',
    tool: 'submit_artifacts',
  });

  const minimal = parseArtifactCustomData(JSON.stringify({ path: 'out/result.webp' }));
  assert.equal(minimal.name, 'result.webp');
  assert.equal(minimal.kind, 'file');
  assert.equal(minimal.size, 0);

  assert.equal(parseArtifactCustomData(JSON.stringify({ path: '.core-ai/tasks/abc.output' })), null);
  assert.equal(parseArtifactCustomData('{}'), null);
  assert.equal(parseArtifactCustomData('not json'), null);
  assert.equal(parseArtifactCustomData(undefined), null);
});

test('dedupeInlineArtifacts replaces older entries for the same path in place', () => {
  const list = dedupeInlineArtifacts([
    { path: 'output/a.png', size: 100 },
    { path: 'output/b.png', size: 200 },
    { path: 'output/a.png', size: 350 },
  ]);
  assert.deepEqual(list, [
    { path: 'output/a.png', size: 350 },
    { path: 'output/b.png', size: 200 },
  ]);
});

test('media classifiers recognize images and videos by content type or extension', () => {
  assert.equal(isPreviewableImageArtifact('photo.png', null), true);
  assert.equal(isPreviewableImageArtifact('photo.WEBP', null), true);
  assert.equal(isPreviewableImageArtifact('noext', 'image/jpeg'), true);
  assert.equal(isPreviewableImageArtifact('report.pdf', 'application/pdf'), false);

  assert.equal(isPreviewableVideoArtifact('clip.mp4', null), true);
  assert.equal(isPreviewableVideoArtifact('clip.webm', 'video/webm'), true);
  assert.equal(isPreviewableVideoArtifact('photo.png', 'image/png'), false);
});

test('extractImageArtifactCandidate accepts workspace image paths and rejects non-images or escapes', () => {
  const ws = 'C:\\Users\\liya\\work';
  assert.equal(extractImageArtifactCandidate(ws, 'output/brunch_phone_milktea.png'), 'output/brunch_phone_milktea.png');
  assert.equal(extractImageArtifactCandidate(ws, 'C:\\Users\\liya\\work\\output\\final.jpg'), 'output/final.jpg');
  assert.equal(extractImageArtifactCandidate(ws, '  ./out/screen.webp  '), 'out/screen.webp');

  assert.equal(extractImageArtifactCandidate(ws, 'output/report.pdf'), null);
  assert.equal(extractImageArtifactCandidate(ws, 'https://example.com/a.png'), null);
  assert.equal(extractImageArtifactCandidate(ws, '../escape.png'), null);
  assert.equal(extractImageArtifactCandidate(ws, 'line1\noutput/a.png'), null);
  assert.equal(extractImageArtifactCandidate(null, 'output/a.png'), null);
});

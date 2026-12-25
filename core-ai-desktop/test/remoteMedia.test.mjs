import { test } from 'node:test';
import assert from 'node:assert/strict';
import remoteMedia from '../dist/test/remoteMedia.js';

const { isRemoteVideoLink, resolveRemoteUrl } = remoteMedia;

test('resolveRemoteUrl accepts absolute http(s) and resolves server-relative /api and /shared paths', () => {
  assert.equal(
    resolveRemoteUrl('https://core-ai.example.com/api/public/artifacts/tok123/content'),
    'https://core-ai.example.com/api/public/artifacts/tok123/content',
  );
  assert.equal(
    resolveRemoteUrl('/api/public/artifacts/tok123/content', 'https://core-ai.example.com/chat'),
    'https://core-ai.example.com/api/public/artifacts/tok123/content',
  );
  assert.equal(
    resolveRemoteUrl('/shared/artifacts/tok123/content', 'https://core-ai.example.com/'),
    'https://core-ai.example.com/shared/artifacts/tok123/content',
  );
  assert.equal(resolveRemoteUrl('/api/public/artifacts/tok123/content', null), null);
  assert.equal(resolveRemoteUrl('javascript:alert(1)', 'https://core-ai.example.com'), null);
  assert.equal(resolveRemoteUrl('/Users/xander/clip.mp4', 'https://core-ai.example.com'), null);
});

test('isRemoteVideoLink matches direct video URLs and Cloud public artifact playback links', () => {
  const artifactUrl = 'https://core-ai.example.com/api/public/artifacts/abc123/content';
  assert.equal(isRemoteVideoLink(artifactUrl, '▶ 点击播放视频'), true);
  assert.equal(isRemoteVideoLink(artifactUrl, '▶ 点击播放'), true);
  assert.equal(isRemoteVideoLink(artifactUrl, 'Download/play video'), true);
  assert.equal(isRemoteVideoLink(artifactUrl, '点击播放'), true);

  // Non-video artifacts on the same public endpoint must NOT become video players.
  assert.equal(isRemoteVideoLink(artifactUrl, '下载报告 PDF'), false);
  assert.equal(isRemoteVideoLink(artifactUrl, 'report.html'), false);
  assert.equal(isRemoteVideoLink('https://example.com/blog', '▶ 点击播放视频'), false);

  // Direct MP4/WebM/MOV URLs always match regardless of link text.
  assert.equal(isRemoteVideoLink('https://cdn.example.com/clips/promo.mp4?sig=xyz', 'Promo'), true);
  assert.equal(isRemoteVideoLink('https://cdn.example.com/clips/demo.webm', 'Open'), true);
});

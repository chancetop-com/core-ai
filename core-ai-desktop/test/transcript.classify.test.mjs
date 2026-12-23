// Tool-use classification: web calls get their own chip row text. Run via `npm test`
// (builds dist/test/transcriptClassify.js).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import classify from '../dist/test/transcriptClassify.js';

const { toolUseKind, toolUseLabel, parseScheduledTaskPrompt } = classify;

test('web search and web fetch map to the web chip', () => {
  assert.equal(toolUseKind('web_search', 'builtin'), 'web');
  assert.equal(toolUseKind('web_fetch', 'builtin'), 'web');
  assert.equal(toolUseKind('grep', 'builtin'), null);
});

test('web rows show the query or the URL', () => {
  assert.equal(toolUseLabel('web', 'web_search', JSON.stringify({ query: 'core-ng' })), 'search · core-ng');
  assert.equal(toolUseLabel('web', 'web_fetch', JSON.stringify({ url: 'https://example.com/a' })), 'fetch · https://example.com/a');
});

test('a web call without parseable arguments falls back to its tool name', () => {
  assert.equal(toolUseLabel('web', 'web_search', 'not json'), 'web_search');
});

test('subagent rows show the model, defaulting to default', () => {
  assert.equal(toolUseLabel('subagent', 'task', JSON.stringify({ subagent_type: 'explore', description: 'Find tokens' })),
    'explore · default · Find tokens');
  assert.equal(toolUseLabel('subagent', 'task', JSON.stringify({ subagent_type: 'explore', description: 'Find tokens', model: 'deepseek-flash' })),
    'explore · deepseek-flash · Find tokens');
});

test('a subagent row keeps the type when the description is missing', () => {
  assert.equal(toolUseLabel('subagent', 'task', JSON.stringify({ subagent_type: 'explore' })), 'explore · default');
});

test('a scheduled task trigger keeps the name and the input after it', () => {
  assert.deepEqual(parseScheduledTaskPrompt('[Scheduled task: daily-digest] Summarize today\nBe brief'),
    { name: 'daily-digest', input: 'Summarize today\nBe brief' });
});

test('a scheduled task trigger without input is still recognized', () => {
  assert.deepEqual(parseScheduledTaskPrompt('[Scheduled task: ping]'), { name: 'ping', input: '' });
  assert.deepEqual(parseScheduledTaskPrompt('[Scheduled task: ping]   '), { name: 'ping', input: '' });
});

test('ordinary user text is not a scheduled task trigger', () => {
  assert.equal(parseScheduledTaskPrompt('check the scheduled task output'), null);
  assert.equal(parseScheduledTaskPrompt('note [Scheduled task: x] inline'), null);
  assert.equal(parseScheduledTaskPrompt(''), null);
  assert.equal(parseScheduledTaskPrompt(undefined), null);
});

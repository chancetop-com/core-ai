// Turn summary line: a reloaded transcript must format a long turn's duration in minutes and
// hours, matching the live "Done · ..." chip instead of reporting raw seconds.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import selectors from '../dist/test/transcriptSelectors.js';

const { summaryText } = selectors;

test('a history turn summary reports long durations in minutes', () => {
  assert.deepEqual(summaryText({ durationMs: 1234000 }), ['✦ 20m 34s']);
  assert.deepEqual(summaryText({ durationMs: 65400 }), ['✦ 1m 5s']);
});

test('a history turn summary reports durations past an hour in hours and minutes', () => {
  assert.deepEqual(summaryText({ durationMs: 3900000 }), ['✦ 1h 5m']);
});

test('waiting time rolls over with the same rules as the duration', () => {
  assert.deepEqual(summaryText({ durationMs: 1234000, waitingMs: 95000 }), ['✦ 20m 34s | Waiting · 1m 35s']);
});

test('short turns keep whole seconds', () => {
  assert.deepEqual(summaryText({ durationMs: 37000 }), ['✦ 37s']);
  assert.deepEqual(summaryText({ durationMs: 5500, waitingMs: 3300 }), ['✦ 6s | Waiting · 3s']);
});

test('a turn a restart cut off does not read like one the user cancelled', () => {
  assert.deepEqual(summaryText({ cancelled: true, interrupted: true }), ['interrupted by a restart']);
  assert.deepEqual(summaryText({ cancelled: true }), ['turn cancelled']);
});

test('an approval timeout or denial states its cause instead of a bare cancellation', () => {
  assert.deepEqual(
    summaryText({ cancelled: true, cancelReason: 'approval_timeout', cancelDetail: 'denied: edit_file, nobody answered the approval request within 5 minutes' }),
    ['approval timed out — denied: edit_file, nobody answered the approval request within 5 minutes'],
  );
  assert.deepEqual(
    summaryText({ cancelled: true, cancelReason: 'approval_denied', cancelDetail: 'denied: edit_file' }),
    ['approval denied — denied: edit_file'],
  );
});

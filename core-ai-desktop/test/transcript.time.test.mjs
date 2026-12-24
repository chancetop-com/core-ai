// Message bubble time labels and elapsed durations: same-day, yesterday, older and cross-year
// timestamps, plus seconds -> minutes -> hours rollover for long turns.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import transcriptTime from '../dist/test/transcriptTime.js';

const { messageTimeLabel, formatElapsed } = transcriptTime;

const local = (year, month, day, hour, minute) => new Date(year, month - 1, day, hour, minute, 0).getTime();

test('same day shows only the 24-hour clock', () => {
  const now = new Date(2026, 10, 5, 18, 0, 0);
  assert.equal(messageTimeLabel(local(2026, 11, 5, 9, 5), now).label, '09:05');
  assert.equal(messageTimeLabel(local(2026, 11, 5, 23, 59), now).label, '23:59');
});

test('yesterday is named, not dated', () => {
  const now = new Date(2026, 10, 5, 0, 10, 0);
  assert.equal(messageTimeLabel(local(2026, 11, 4, 14, 32), now).label, 'Yesterday 14:32');
});

test('older messages carry month, day, and the year only when it differs', () => {
  const now = new Date(2026, 10, 5, 12, 0, 0);
  assert.equal(messageTimeLabel(local(2026, 10, 3, 8, 7), now).label, 'Oct 3, 08:07');
  assert.equal(messageTimeLabel(local(2025, 12, 31, 23, 0), now).label, 'Dec 31, 2025, 23:00');
});

test('the tooltip keeps the full local timestamp and bad input is rejected', () => {
  const stamp = local(2026, 11, 5, 14, 32);
  assert.equal(messageTimeLabel(stamp, new Date(2026, 10, 5, 18, 0, 0)).title, new Date(stamp).toLocaleString());
  assert.equal(messageTimeLabel(Number.NaN), null);
});

test('elapsed durations stay in seconds only while under a minute', () => {
  assert.equal(formatElapsed(0), '0s');
  assert.equal(formatElapsed(999), '1s');
  assert.equal(formatElapsed(37000), '37s');
  assert.equal(formatElapsed(59999), '1m 0s');
});

test('elapsed durations roll into minutes and seconds', () => {
  assert.equal(formatElapsed(60000), '1m 0s');
  assert.equal(formatElapsed(65400), '1m 5s');
  assert.equal(formatElapsed(1234000), '20m 34s');
  assert.equal(formatElapsed(3599000), '59m 59s');
});

test('elapsed durations roll into hours once past an hour', () => {
  assert.equal(formatElapsed(3600000), '1h 0m');
  assert.equal(formatElapsed(3900000), '1h 5m');
  assert.equal(formatElapsed(7325000), '2h 2m');
});

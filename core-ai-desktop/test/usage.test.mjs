// Time windows and number formats of the Usage page. Windows follow the calendar, so the DST cases ask
// for a zone that has them; every case must hold in any zone, because not every platform honors TZ.
process.env.TZ = 'America/New_York';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import usage from '../dist/test/usage.js';

const {
  axisTicks, bucketIndex, bucketStarts, cloudWindow, fillCloudDays, formatCount, formatDuration, formatPercent, formatUsd,
  normalizeRange, rangeStart, successRate, emptyTotals,
} = usage;

const at = (...parts) => new Date(...parts).getTime();

test('a range covers whole local days and ends today', () => {
  const now = at(2026, 11, 25, 17, 30);
  assert.equal(rangeStart('today', now), at(2026, 11, 25));
  assert.equal(rangeStart('7d', now), at(2026, 11, 19));
  assert.equal(rangeStart('all', now), null);
  const { unit, starts } = bucketStarts('7d', now, null);
  assert.equal(unit, 'day');
  assert.deepEqual([starts.length, starts[0], starts[6]], [7, at(2026, 11, 19), at(2026, 11, 25)]);
  assert.equal(bucketStarts('today', now, null).starts.length, 24);
});

test('a daylight-saving change neither drops nor doubles a day', () => {
  // Clocks went forward on 2026-03-08: that local day is 23 hours long.
  const { starts } = bucketStarts('7d', at(2026, 2, 10, 9), null);
  assert.deepEqual(starts.map((start) => new Date(start).getDate()), [4, 5, 6, 7, 8, 9, 10]);
  assert.ok(starts.every((start) => new Date(start).getHours() === 0));
  assert.equal(bucketIndex(starts, at(2026, 2, 8, 23, 59)), 4);
  assert.equal(bucketIndex(starts, at(2026, 2, 9, 0, 0)), 5);
});

test('all time grows from days to months and always starts at the first use', () => {
  const now = at(2026, 11, 25, 12);
  assert.equal(bucketStarts('all', now, at(2026, 11, 24)).starts.length, 7);
  assert.equal(bucketStarts('all', now, at(2026, 11, 1, 8)).starts.length, 25);
  const long = bucketStarts('all', now, at(2025, 10, 30));
  assert.equal(long.unit, 'month');
  assert.deepEqual([long.starts.length, long.starts[0]], [14, at(2025, 10, 1)]);
  assert.equal(bucketIndex(long.starts, at(2025, 10, 30)), 0);
  assert.equal(bucketIndex(long.starts, at(2025, 9, 31)), -1);
});

test('the cloud window is counted in UTC days and gaps become zeroes', () => {
  // An hour and a half into the UTC day, while most of the Americas is still on the day before.
  const { from, to, dates } = cloudWindow('7d', Date.UTC(2026, 11, 26, 1, 30));
  assert.deepEqual([from, to, dates.length], ['2026-12-20', '2026-12-26', 7]);
  const filled = fillCloudDays(dates, [{ date: '2026-12-22', inputTokens: 5, outputTokens: 1, cachedTokens: 0, costUsd: 0.1 }]);
  assert.equal(filled.length, 7);
  assert.deepEqual(filled.map((day) => day.inputTokens), [0, 0, 5, 0, 0, 0, 0]);
});

test('an unknown range falls back to a week', () => {
  assert.equal(normalizeRange('30d'), '30d');
  assert.equal(normalizeRange({ range: 'all' }), '7d');
});

test('numbers keep their meaning when shortened', () => {
  assert.deepEqual([0, 999, 9999, 10_000, 12_940, 999_950, 1_250_000, 3e9].map(formatCount),
    ['0', '999', '9,999', '10K', '12.9K', '1M', '1.3M', '3B']);
  assert.deepEqual([0, 0.00001, 0.0068, 1.256, 1234.5].map(formatUsd), ['$0', '<$0.0001', '$0.0068', '$1.26', '$1,234.50']);
  assert.deepEqual([0, 0.0004, 0.5, 0.9996, 1].map(formatPercent), ['0%', '<0.1%', '50%', '99.9%', '100%']);
  assert.deepEqual([420, 3702, 59_990, 125_000, 7_260_000].map(formatDuration), ['420ms', '3.7s', '1m 0s', '2m 5s', '2h 1m']);
});

test('axis ticks are round, cover the maximum and stay whole for counts', () => {
  assert.deepEqual(axisTicks(97, true), [0, 25, 50, 75, 100]);
  assert.deepEqual(axisTicks(3, true), [0, 1, 2, 3]);
  assert.deepEqual(axisTicks(0, true), [0, 1]);
  assert.ok(axisTicks(0.0137, false).at(-1) >= 0.0137);
  assert.ok(axisTicks(0.3, false).every((tick) => String(tick).length < 6));
});

test('cancelled requests do not count against the success rate', () => {
  assert.equal(successRate({ ...emptyTotals(), completed: 3, failed: 1, cancelled: 6 }), 0.75);
  assert.equal(successRate({ ...emptyTotals(), cancelled: 2 }), null);
});

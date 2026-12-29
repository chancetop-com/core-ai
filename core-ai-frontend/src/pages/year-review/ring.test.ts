import { describe, expect, it } from 'vitest';
import { RING_RADIUS, RING_SIZE, dayAt, daysIn, ringOf } from './ring';

const dots = (path: string) => path.split('h0').length - 1;
const ring = (days: [date: string, messages: number][], through = '2026-12-31', records_since?: string) =>
  ringOf({ year: 2026, through, records_since, days: days.map(([date, messages]) => ({ date, messages })) });
const lengthOf = (path: string) => {
  const [x1, y1, x2, y2] = (path.match(/-?[\d.]+/g) ?? []).map(Number);
  return Math.hypot(x2 - x1, y2 - y1);
};

describe('the ring of a year', () => {
  it('has a place for every day, leap years included', () => {
    expect(daysIn(2026)).toBe(365);
    expect(daysIn(2028)).toBe(366);
    const { rays, quietDays, unknownDays, months } = ring([['2026-01-01', 4], ['2026-12-29', 1]], '2026-12-29');

    expect(rays.map(ray => ray.place)).toEqual([0, 362]);
    expect(dots(quietDays)).toBe(361);
    expect(dots(unknownDays)).toBe(2);
    expect(months).toHaveLength(12);
  });

  it('does not pass off days without records as quiet ones', () => {
    const { quietDays, unknownDays } = ring([['2026-04-14', 1]], '2026-12-29', '2026-04-14');

    expect(dots(unknownDays)).toBe(103 + 2);
    expect(dots(quietDays)).toBe(365 - 103 - 2 - 1);
  });

  it('draws a busy day longer, without letting it dwarf the others', () => {
    const [most, quarter, least] = ring([['2026-03-01', 100], ['2026-03-02', 25], ['2026-03-03', 1]]).rays.map(ray => lengthOf(ray.path));

    expect(most).toBeCloseTo(124, 0);
    expect(quarter).toBeGreaterThan(most / 3);
    expect(quarter).toBeLessThan(most);
    expect(least).toBeGreaterThan(12);
  });

  it('does not make three quiet days look like three busy ones', () => {
    for (const ray of ring([['2026-12-08', 3], ['2026-12-09', 3], ['2026-12-21', 3]]).rays) expect(lengthOf(ray.path)).toBeLessThan(62);
  });

  it('is whole and empty for somebody who never wrote', () => {
    const { rays, quietDays, unknownDays } = ring([]);

    expect(rays).toEqual([]);
    expect(dots(quietDays)).toBe(365);
    expect(unknownDays).toBe('');
  });

  it('knows which day is pointed at', () => {
    for (const { place, path } of ring([['2026-07-14', 3], ['2026-01-01', 3], ['2026-12-31', 3]]).rays) {
      const [x, y] = (path.match(/L(-?[\d.]+) (-?[\d.]+)/) ?? []).slice(1).map(Number);
      expect(dayAt(2026, x, y)).toBe(place);
    }
    expect(dayAt(2026, RING_SIZE / 2 + 5, RING_SIZE / 2 - RING_RADIUS)).toBe(1);
    expect(dayAt(2026, RING_SIZE / 2, RING_SIZE / 2)).toBeNull();
  });
});

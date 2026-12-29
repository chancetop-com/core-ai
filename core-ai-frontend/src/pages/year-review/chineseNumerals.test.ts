import { describe, expect, it } from 'vitest';
import { chineseCount, chineseNumber } from './chineseNumerals';

describe('Chinese numerals', () => {
  it('reads whole numbers the way they are said', () => {
    const readings: [number, string][] = [
      [0, '零'], [1, '一'], [10, '十'], [12, '十二'], [20, '二十'], [101, '一百零一'], [110, '一百一十'], [365, '三百六十五'],
      [1000, '一千'], [1001, '一千零一'], [1021, '一千零二十一'], [2010, '二千零一十'], [9999, '九千九百九十九'],
      [10_000, '一万'], [10_005, '一万零五'], [12_000, '一万二千'], [100_000, '十万'], [120_345, '十二万零三百四十五'], [1_000_010, '一百万零一十'],
    ];
    for (const [value, reading] of readings) expect(chineseNumber(value)).toBe(reading);
  });

  it('counts with 两 where people do', () => {
    const counts: [number, string][] = [
      [1, '一'], [2, '两'], [12, '十二'], [20, '二十'], [22, '二十二'], [200, '二百'], [2000, '两千'], [2614, '两千六百一十四'], [20_000, '两万'], [200_000, '二十万'],
    ];
    for (const [value, reading] of counts) expect(chineseCount(value)).toBe(reading);
  });
});

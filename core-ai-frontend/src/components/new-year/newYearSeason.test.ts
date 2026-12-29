import { describe, expect, it } from 'vitest';
import { greetingName, isNewYearGreeting, isNewYearSeason, lastMidnight, newYearMoment } from './newYearSeason';

type Time = [year: number, month: number, day: number, hour?: number, minute?: number, second?: number];

const at = (...time: Time) => newYearMoment(new Date(...time));

describe('the New Year season', () => {
  it('lasts from the end of December until the Lantern Festival, once', () => {
    expect(isNewYearSeason(new Date(2026, 11, 26, 23, 59, 59))).toBe(false);
    expect(isNewYearSeason(new Date(2026, 11, 27))).toBe(true);
    expect(isNewYearSeason(new Date(2027, 1, 20, 23, 59, 59))).toBe(true);
    expect(isNewYearSeason(new Date(2027, 1, 21))).toBe(false);
    expect(isNewYearSeason(new Date(2027, 11, 30))).toBe(false);
  });

  it('counts down to New Year in days, hours and minutes', () => {
    expect(at(2026, 11, 27).clock).toBe('5 days to 2027');
    expect(at(2026, 11, 30, 18).clock).toBe('2 days to 2027');
    expect(at(2026, 11, 31).clock).toBe('1 day to 2027');
    expect(at(2026, 11, 31, 0, 0, 1).clock).toBe('23 hours to 2027');
    expect(at(2026, 11, 31, 22, 59).clock).toBe('1 hour to 2027');
    expect(at(2026, 11, 31, 23, 15).clock).toBe('45 minutes to 2027');
    expect(at(2026, 11, 31, 23, 59, 59)).toEqual({ headline: '辞旧迎新', greeting: 'Almost 2027', clock: '1 minute to 2027' });
  });

  it('wishes a happy new year for two weeks', () => {
    expect(at(2027, 0, 1)).toEqual({ headline: '新年快乐', greeting: 'Happy New Year', clock: 'Day 1 of 2027' });
    expect(at(2027, 0, 14, 23, 59).clock).toBe('Day 14 of 2027');
  });

  it('looks forward to Chinese New Year from the Laba Festival on', () => {
    expect(at(2027, 0, 15)).toEqual({
      headline: '聊赠一枝春', greeting: 'Chinese New Year is near', clock: '22 days to 春节', clockInEnglish: '22 days to Chinese New Year',
    });
    expect(at(2027, 1, 5, 22, 30).clock).toBe('1 hour to 春节');
  });

  it('counts the days of the first moon until the Lantern Festival', () => {
    expect(at(2027, 1, 6)).toEqual({
      headline: '新春快乐', greeting: 'Happy Chinese New Year', clock: '正月初一', clockInEnglish: 'Day 1 of Chinese New Year',
    });
    expect(at(2027, 1, 8, 9).clock).toBe('正月初三');
    expect(at(2027, 1, 15).clock).toBe('正月初十');
    expect(at(2027, 1, 16).clock).toBe('正月十一');
    expect(at(2027, 1, 20, 23, 59)).toMatchObject({ clock: '正月十五', clockInEnglish: 'Day 15 of Chinese New Year' });
  });

  it('has two midnights to celebrate', () => {
    expect(lastMidnight(new Date(2026, 11, 31, 23, 59))).toBeNull();
    expect(lastMidnight(new Date(2027, 0, 1))).toBe(new Date(2027, 0, 1).getTime());
    expect(lastMidnight(new Date(2027, 1, 5, 23, 59))).toBe(new Date(2027, 0, 1).getTime());
    expect(lastMidnight(new Date(2027, 1, 6))).toBe(new Date(2027, 1, 6).getTime());
  });

  it('knows a New Year greeting in Chinese and English', () => {
    const greetings = [
      'Happy New Year!', 'happy  new year team', 'Happy Chinese New Year', 'happy lunar new year', 'Happy Spring Festival',
      '大家新年快乐', '元旦快乐', '新年好呀', '新春快乐', '春节快乐', '过年好', '过年好，帮我看看这个报表', '恭喜发财', '🎆', '🧧',
    ];
    const everythingElse = ['new year budget', '新年计划', '春节放假安排', '过年加班吗', '春节好玩的地方有哪些？', '过年好吃的家常菜', '新年好物推荐', 'happy birthday', ''];
    for (const text of greetings) expect(isNewYearGreeting(text), text).toBe(true);
    for (const text of everythingElse) expect(isNewYearGreeting(text), text).toBe(false);
  });

  it('greets nobody by an e-mail address', () => {
    expect(greetingName('Li Wei')).toBe('Li Wei');
    expect(greetingName('li.wei@example.com')).toBe('li.wei');
    expect(greetingName('  ')).toBeUndefined();
    expect(greetingName(undefined)).toBeUndefined();
  });
});

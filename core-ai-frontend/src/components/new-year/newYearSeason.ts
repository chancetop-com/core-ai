import { useEffect, useState } from 'react';

// One season only: it begins in the last days of 2026 and is over after the Lantern Festival, the end of Chinese New
// Year. The lunar days are those of the Hong Kong Observatory; the calendars built into browsers are a day late in 2027.
// They are days where the viewer is, worked out on demand: a laptop may travel to another time zone with the page open.
const seasonBegins = () => new Date(2026, 11, 27);
const newYear = () => new Date(2027, 0, 1);
/** Laba, the eighth day of the last lunar month: from here on people look forward to Chinese New Year. */
const laba = () => new Date(2027, 0, 15);
const chineseNewYear = () => new Date(2027, 1, 6);
const seasonIsOver = () => new Date(2027, 1, 21);

/** The year that is looked back on. */
export const REVIEW_YEAR = 2026;
export const REVIEW_PATH = `/year-in-review/${REVIEW_YEAR}`;

export const NEW_YEAR_GREETING_EVENT = 'core-ai-new-year-greeting';

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;
const TICK_MS = 30_000;

const NEW_YEAR_GREETING_PATTERN =
  /happy\s+((chinese|lunar)\s+)?new\s+year|happy\s+spring\s+festival|(新年|元旦|跨年|新春|春节|过年)(快乐|好(?=[呀啊哇哈]|\P{L}|$))|恭喜发财|[🎆🎇🥂🧧🏮]/iu;

export function isNewYearSeason(now: Date = new Date()): boolean {
  return now >= seasonBegins() && now < seasonIsOver();
}

export interface NewYearMoment {
  /** In Chinese, for the banner. */
  headline: string;
  greeting: string;
  /** How far away the next New Year is, or how long the last one has been here. */
  clock: string;
  /** The same for those who do not read Chinese, where the clock is written in it. */
  clockInEnglish?: string;
}

function timeUntil(date: Date, now: Date): string {
  const left = date.getTime() - now.getTime();
  const [count, unit] = left >= DAY
    ? [Math.ceil(left / DAY), 'day']
    : left >= HOUR
      ? [Math.floor(left / HOUR), 'hour']
      : [Math.max(1, Math.ceil(left / MINUTE)), 'minute'];
  return `${count} ${unit}${count === 1 ? '' : 's'}`;
}

/** 1 on the first day itself. */
function daysSince(first: Date, now: Date): number {
  return Math.round((new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime() - first.getTime()) / DAY) + 1;
}

/** 正月初一 to 正月十五 */
function dayOfFirstMoon(day: number): string {
  return `正月${day <= 10 ? '初' : '十'}${'一二三四五六七八九十'[(day - 1) % 10]}`;
}

export function newYearMoment(now: Date): NewYearMoment {
  if (now < newYear()) return { headline: '辞旧迎新', greeting: 'Almost 2027', clock: `${timeUntil(newYear(), now)} to 2027` };
  if (now < laba()) return { headline: '新年快乐', greeting: 'Happy New Year', clock: `Day ${daysSince(newYear(), now)} of 2027` };
  if (now < chineseNewYear()) {
    const left = timeUntil(chineseNewYear(), now);
    // from a poem of the fifth century that came with a branch of plum blossom: "accept, for now, this branch of spring"
    return { headline: '聊赠一枝春', greeting: 'Chinese New Year is near', clock: `${left} to 春节`, clockInEnglish: `${left} to Chinese New Year` };
  }
  const day = daysSince(chineseNewYear(), now);
  return { headline: '新春快乐', greeting: 'Happy Chinese New Year', clock: dayOfFirstMoon(day), clockInEnglish: `Day ${day} of Chinese New Year` };
}

/** The last of the two midnights people stay up for, once it is past. */
export function lastMidnight(now: Date): number | null {
  return [chineseNewYear(), newYear()].find(midnight => midnight <= now)?.getTime() ?? null;
}

/** Follows the clock, and is on time at both midnights. */
export function useNewYearNow(): Date {
  const [now, setNow] = useState(() => new Date());
  useEffect(() => {
    const update = () => setNow(new Date());
    const next = [newYear(), chineseNewYear()].find(midnight => midnight > now);
    const timer = window.setTimeout(update, next ? Math.min(TICK_MS, next.getTime() - now.getTime() + 1) : TICK_MS);
    document.addEventListener('visibilitychange', update);
    return () => {
      window.clearTimeout(timer);
      document.removeEventListener('visibilitychange', update);
    };
  }, [now]);
  return now;
}

/** Lets the greeting down from the top of the window. */
export function wishHappyNewYear(): void {
  window.dispatchEvent(new Event(NEW_YEAR_GREETING_EVENT));
}

export function isNewYearGreeting(text: string): boolean {
  return NEW_YEAR_GREETING_PATTERN.test(text);
}

/** People without a name are known by their e-mail address, which is no way to greet anybody. */
export function greetingName(name: string | undefined): string | undefined {
  const trimmed = name?.trim();
  if (!trimmed) return undefined;
  const at = trimmed.indexOf('@');
  return at > 0 ? trimmed.slice(0, at) : trimmed;
}

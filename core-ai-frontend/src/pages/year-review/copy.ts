import type { YearReview, YearReviewLanguage } from '../../api/yearReview';
import { chineseCount, chineseNumber } from './chineseNumerals';

const ENGLISH_MONTH = new Intl.DateTimeFormat('en-US', { month: 'short', timeZone: 'UTC' });
const ENGLISH_DATE = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'long', timeZone: 'UTC' });
const FIRST_REVIEW = 2026;
/** Fewer days than this have no busiest one worth pointing out, and make no run. */
const DAYS_WORTH_COMPARING = 3;

/** Dates arrive as yyyy-MM-dd in the person's time zone; reading them as UTC keeps them on that day. */
function parseDay(date: string): Date {
  return new Date(`${date}T00:00:00Z`);
}

function count(value: number): string {
  return value.toLocaleString('en-US');
}

function plural(value: number, one: string, many = `${one}s`): string {
  return `${count(value)} ${value === 1 ? one : many}`;
}

function times(value: number): string {
  return value === 1 ? 'once' : `${count(value)} times`;
}

function chineseDay(date: string): string {
  const day = parseDay(date);
  return `${chineseNumber(day.getUTCMonth() + 1)}月${chineseNumber(day.getUTCDate())}日`;
}

function englishDay(date: string): string {
  return ENGLISH_DATE.format(parseDay(date));
}

/** Nights run from ten in the evening until five in the morning. */
function chineseTime(time: string): string {
  const [hour, minute] = time.split(':').map(Number);
  const minutes = minute === 0 ? '整' : `${minute < 10 ? '零' : ''}${chineseNumber(minute)}分`;
  if (hour === 0) return `零点${minutes}`;
  return hour > 12 ? `夜里${chineseCount(hour - 12)}点${minutes}` : `凌晨${chineseCount(hour)}点${minutes}`;
}

/** A name that begins or ends in Latin letters keeps a space between itself and the Chinese around it. */
function afterChinese(name: string): string {
  return /^\p{Script=Han}/u.test(name) ? name : ` ${name}`;
}

function beforeChinese(name: string): string {
  return /\p{Script=Han}$/u.test(name) ? name : `${name} `;
}

/** A column has room for about this much of a name. */
function clip(name: string): string {
  const characters = [...name];
  return characters.length > 26 ? `${characters.slice(0, 25).join('')}…` : name;
}

function whenWorthComparing(review: YearReview, line: string): string {
  return review.days.length >= DAYS_WORTH_COMPARING ? line : '';
}

/** The year in a few lines, each of them true for this person. */
function chineseLines(review: YearReview): string[] {
  const { conversations, messages, busiest_day, latest_night, longest_streak, favourite_agent, images, videos, agents_built } = review;
  const made = [images > 0 && `图片${chineseCount(images)}次`, videos > 0 && `视频${chineseCount(videos)}次`].filter(Boolean).join('，');
  return [
    conversations > 0 && `有过${chineseCount(conversations)}段对话`,
    messages > 0 && `写下${chineseCount(messages)}条消息`,
    busiest_day && whenWorthComparing(review, `${chineseDay(busiest_day.date)}，聊得最多`),
    latest_night && `${chineseDay(latest_night.date)}，${chineseTime(latest_night.time)}你也在`,
    longest_streak >= DAYS_WORTH_COMPARING && `最长的一次，连着来了${chineseCount(longest_streak)}天`,
    favourite_agent && `最常找的，是${favourite_agent.personal_assistant ? '你的个人助手' : afterChinese(clip(favourite_agent.name))}`,
    made && `生成${made}`,
    agents_built > 0 && `搭了${chineseCount(agents_built)}个自己的智能体`,
  ].filter(line => !!line) as string[];
}

function englishLines(review: YearReview): string[] {
  const { conversations, messages, busiest_day, latest_night, longest_streak, favourite_agent, images, videos, agents_built } = review;
  const made = [images > 0 && `pictures ${times(images)}`, videos > 0 && `videos ${times(videos)}`].filter(Boolean).join(' and ');
  return [
    conversations > 0 && `${plural(conversations, 'conversation')}, with ${plural(messages, 'message')} from you.`,
    busiest_day && whenWorthComparing(review, `Your busiest day was ${englishDay(busiest_day.date)}.`),
    latest_night && `On ${englishDay(latest_night.date)} you were here at ${latest_night.time}.`,
    longest_streak >= DAYS_WORTH_COMPARING && `Your longest run was ${plural(longest_streak, 'day')} in a row.`,
    favourite_agent && `The one you talked to most: ${favourite_agent.personal_assistant ? 'your personal assistant' : favourite_agent.name}.`,
    made && `You made ${made}.`,
    agents_built > 0 && `You built ${plural(agents_built, 'agent')} of your own.`,
  ].filter(line => !!line) as string[];
}

/** What stands in the middle of the ring: a number, its unit where the language has one, and a line below. */
export interface Caption {
  number: number;
  unit?: string;
  text: string;
}

export interface Copy {
  htmlLang: string;
  title: (name: string | undefined, year: number) => string;
  opening: string;
  failed: string;
  notOpen: (year: number) => string;
  retry: string;
  writing: string;
  ringLabel: (days: number, year: number) => string;
  months: string[];
  daysHere: (days: number) => Caption;
  messagesOn: (messages: number, date: string) => Caption;
  lines: (review: YearReview) => string[];
  /** The way back to work, depending on whether the year is over. */
  goOn: (year: number, yearIsOver: boolean) => string;
  close: string;
  footnote: (review: YearReview) => string;
}

const zh: Copy = {
  htmlLang: 'zh-CN',
  title: (name, year) => `${name ? `${beforeChinese(name)}的` : '你的'} ${year}`,
  opening: '正在翻开这一年……',
  failed: '这一页暂时打不开，稍后再试一次。',
  notOpen: year => (year < FIRST_REVIEW ? `${year} 年没有年终回顾，最早的一份是 ${FIRST_REVIEW} 年的。` : '这一年还没走完，年终回顾 12 月 27 日开放。'),
  retry: '再试一次',
  writing: '正在给你写这一年的一句话……',
  ringLabel: (days, year) => `${year} 年的年轮，每根线是你来过的一天，一共 ${days} 天`,
  months: Array.from({ length: 12 }, (_, month) => `${chineseNumber(month + 1)}月`),
  daysHere: days => ({ number: days, unit: '天', text: '你来过这里' }),
  messagesOn: (messages, date) => ({ number: messages, unit: '条', text: `写在${chineseDay(date)}` }),
  lines: chineseLines,
  goOn: (year, yearIsOver) => (yearIsOver ? '去聊几句' : `趁 ${year} 还没走完，再聊几句`),
  close: '关闭',
  footnote: ({ time_zone, records_since }) => [
    '只数从你的账号发出的消息：网页上的，和桌面端里发给云端智能体的；不算定时任务、测试对话和删掉的聊天。',
    records_since && `聊天从${chineseDay(records_since)}开始保存，更早的日子没有记录。`,
    `时间以 ${time_zone} 时区为准。这一页只有你自己能看到。`,
  ].filter(Boolean).join(''),
};

const en: Copy = {
  htmlLang: 'en',
  title: (name, year) => `${name ? `${name}’s` : 'Your'} ${year}`,
  opening: 'Opening your year…',
  failed: 'This page cannot be opened right now. Try again in a moment.',
  notOpen: year => (year < FIRST_REVIEW ? `There is no review of ${year}; the first one is of ${FIRST_REVIEW}.` : 'This year is not over yet. Its review opens on 27 December.'),
  retry: 'Try again',
  writing: 'Writing a few words about your year…',
  ringLabel: (days, year) => `The ring of ${year}. Every line is a day you were here, ${plural(days, 'day')} in all`,
  months: Array.from({ length: 12 }, (_, month) => ENGLISH_MONTH.format(new Date(Date.UTC(FIRST_REVIEW, month, 1)))),
  daysHere: days => ({ number: days, text: days === 1 ? 'day you were here' : 'days you were here' }),
  messagesOn: (messages, date) => ({ number: messages, text: `${messages === 1 ? 'message' : 'messages'} on ${englishDay(date)}` }),
  lines: englishLines,
  goOn: (year, yearIsOver) => (yearIsOver ? 'Go to chat' : `Have one more chat in ${year}`),
  close: 'Close',
  footnote: ({ time_zone, records_since }) => [
    'Counts the messages sent from your account, on the web and to cloud agents in the desktop app, leaving out scheduled tasks, test chats and deleted chats.',
    records_since && `Chats have been kept since ${englishDay(records_since)}; there are no records of earlier days.`,
    `Times are in the ${time_zone} time zone. Only you can see this page.`,
  ].filter(Boolean).join(' '),
};

export const COPY: Record<YearReviewLanguage, Copy> = { zh, en };

export function browserLanguage(): YearReviewLanguage {
  return typeof navigator !== 'undefined' && navigator.language?.toLowerCase().startsWith('zh') ? 'zh' : 'en';
}

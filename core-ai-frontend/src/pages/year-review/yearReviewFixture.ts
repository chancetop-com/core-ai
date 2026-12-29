import type { YearReview } from '../../api/yearReview';

/** For tests: somebody who often wrote at night, in Chinese. */
export function makeReview(change: Partial<YearReview> = {}): YearReview {
  return {
    year: 2026,
    time_zone: 'Asia/Shanghai',
    through: '2026-12-29',
    days: [{ date: '2026-08-13', messages: 3 }, { date: '2026-08-14', messages: 40 }, { date: '2026-10-05', messages: 62 }],
    messages: 105,
    conversations: 12,
    longest_streak: 2,
    busiest_day: { date: '2026-10-05', messages: 62 },
    latest_night: { date: '2026-08-14', time: '02:47' },
    favourite_agent: { name: 'Code Reviewer', personal_assistant: false },
    images: 0,
    videos: 0,
    agents_built: 0,
    blessing: { characters: '清风明月', meaning: 'A light breeze and a bright moon' },
    letter: {
      language: 'zh',
      zh: { sentence: '你常在夜深的时候打开对话框，问题一个接着一个。', wish: '愿 2027 年灵感来得早些，夜晚留给你自己。' },
      en: { sentence: 'You often opened a chat late in the evening.', wish: 'May good ideas come earlier in 2027.' },
    },
    letter_pending: false,
    ...change,
  };
}

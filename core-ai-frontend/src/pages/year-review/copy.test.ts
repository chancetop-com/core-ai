import { describe, expect, it } from 'vitest';
import { COPY } from './copy';
import { makeReview } from './yearReviewFixture';

const NOTHING = {
  days: [], messages: 0, conversations: 0, longest_streak: 0, busiest_day: null, latest_night: null, favourite_agent: null,
};

describe('the year in a few lines', () => {
  it('is told in Chinese with Chinese numerals', () => {
    expect(COPY.zh.lines(makeReview({ longest_streak: 20, images: 12, videos: 2, agents_built: 2 }))).toEqual([
      '有过十二段对话',
      '写下一百零五条消息',
      '十月五日，聊得最多',
      '八月十四日，凌晨两点四十七分你也在',
      '最长的一次，连着来了二十天',
      '最常找的，是 Code Reviewer',
      '生成图片十二次，视频两次',
      '搭了两个自己的智能体',
    ]);
  });

  it('is told in English, one or many', () => {
    expect(COPY.en.lines(makeReview({ longest_streak: 20, images: 12, videos: 1, agents_built: 1 }))).toEqual([
      '12 conversations, with 105 messages from you.',
      'Your busiest day was 5 October.',
      'On 14 August you were here at 02:47.',
      'Your longest run was 20 days in a row.',
      'The one you talked to most: Code Reviewer.',
      'You made pictures 12 times and videos once.',
      'You built 1 agent of your own.',
    ]);
  });

  it('leaves out what is not worth saying about a year that has barely begun', () => {
    const review = makeReview({ ...NOTHING, days: [{ date: '2026-12-28', messages: 1 }], messages: 1, conversations: 1, longest_streak: 1, busiest_day: { date: '2026-12-28', messages: 1 } });

    expect(COPY.zh.lines(review)).toEqual(['有过一段对话', '写下一条消息']);
    expect(COPY.en.lines(review)).toEqual(['1 conversation, with 1 message from you.']);
  });

  it('shows what somebody made who never chatted, and nothing for an empty year', () => {
    expect(COPY.zh.lines(makeReview({ ...NOTHING, videos: 3, agents_built: 1 }))).toEqual(['生成视频三次', '搭了一个自己的智能体']);
    expect(COPY.en.lines(makeReview({ ...NOTHING, videos: 3, agents_built: 1 }))).toEqual(['You made videos 3 times.', 'You built 1 agent of your own.']);
    expect(COPY.zh.lines(makeReview(NOTHING))).toEqual([]);
  });

  it('calls the assistant everybody has by what it is, and sets names the way each script wants them', () => {
    const favourite = (name: string, personal_assistant = false) => {
      const review = makeReview({ favourite_agent: { name, personal_assistant } });
      return [COPY.zh.lines(review).at(-1), COPY.en.lines(review).at(-1)];
    };

    expect(favourite('Assistant', true)).toEqual(['最常找的，是你的个人助手', 'The one you talked to most: your personal assistant.']);
    expect(favourite('菜单助手')[0]).toBe('最常找的，是菜单助手');
    expect(favourite('Quarterly Menu Performance and Pricing Assistant')).toEqual([
      '最常找的，是 Quarterly Menu Performanc…', 'The one you talked to most: Quarterly Menu Performance and Pricing Assistant.',
    ]);
    expect(COPY.zh.title('王小明', 2026)).toBe('王小明的 2026');
    expect(COPY.zh.title('Li Wei', 2026)).toBe('Li Wei 的 2026');
    expect(COPY.zh.title(undefined, 2026)).toBe('你的 2026');
  });

  it('says the time of a night the way people do', () => {
    const night = (time: string) => COPY.zh.lines(makeReview({ latest_night: { date: '2026-08-14', time } }))[3];

    expect(night('22:00')).toBe('八月十四日，夜里十点整你也在');
    expect(night('23:05')).toBe('八月十四日，夜里十一点零五分你也在');
    expect(night('00:30')).toBe('八月十四日，零点三十分你也在');
    expect(night('02:00')).toBe('八月十四日，凌晨两点整你也在');
  });

  it('says from when on chats were kept, if that was during the year', () => {
    expect(COPY.zh.footnote(makeReview({ records_since: '2026-04-14' }))).toContain('聊天从四月十四日开始保存');
    expect(COPY.en.footnote(makeReview({ records_since: '2026-04-14' }))).toContain('since 14 April');
    expect(COPY.zh.footnote(makeReview())).not.toContain('开始保存');
  });
});

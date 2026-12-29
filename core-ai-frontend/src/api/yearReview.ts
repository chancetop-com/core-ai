import { request } from './client';

export type YearReviewLanguage = 'zh' | 'en';

export interface YearReviewDay {
  /** yyyy-MM-dd in the person's time zone */
  date: string;
  messages: number;
}

export interface YearReviewText {
  sentence: string;
  wish: string;
}

export interface YearReviewLetter {
  /** What the person mostly writes in; empty when there is nothing to tell it from. */
  language?: YearReviewLanguage | null;
  zh: YearReviewText;
  en: YearReviewText;
}

export interface YearReview {
  year: number;
  time_zone: string;
  /** Last day that is counted. */
  through: string;
  /** The day the server began to keep chats, when that was after the year had begun: earlier days are unknown, not empty. */
  records_since?: string | null;
  days: YearReviewDay[];
  messages: number;
  conversations: number;
  longest_streak: number;
  /** Empty when no single day stands out. */
  busiest_day?: YearReviewDay | null;
  latest_night?: { date: string; time: string } | null;
  /** Empty when it was deleted or is no longer theirs to see. */
  favourite_agent?: { name: string; personal_assistant: boolean } | null;
  images: number;
  videos: number;
  agents_built: number;
  /** Four characters that suit the person's year, and what they mean in English. */
  blessing: { characters: string; meaning: string };
  /** A ready-made letter stands in while the personal one is pending. */
  letter: YearReviewLetter;
  letter_pending: boolean;
}

export interface YearReviewLetterProgress {
  pending: boolean;
  letter?: YearReviewLetter | null;
}

export const yearReviewApi = {
  get: (year: number, timeZone: string) =>
    request<YearReview>(`/api/user/year-review/${year}?time_zone=${encodeURIComponent(timeZone)}`),
  letter: (year: number) => request<YearReviewLetterProgress>(`/api/user/year-review/${year}/letter`),
};

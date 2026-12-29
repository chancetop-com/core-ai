import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiRequestError } from '../../api/client';
import { yearReviewApi } from '../../api/yearReview';
import YearReview from './YearReview';
import { makeReview } from './yearReviewFixture';

vi.mock('../../api/auth', () => ({ useAuth: () => ({ user: { userId: 'li.wei@example.com', name: 'Li Wei' } }) }));

async function open(year = '2026') {
  const page = render(
    <MemoryRouter initialEntries={[`/year-in-review/${year}`]}>
      <Routes><Route path="/year-in-review/:year" element={<YearReview />} /></Routes>
    </MemoryRouter>,
  );
  await act(async () => { await vi.advanceTimersByTimeAsync(0); });
  return page;
}

const text = () => document.body.textContent;

describe('YearReview', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 11, 29));
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('shows the year, the sentence, the blessing and the wish in the language of the person', async () => {
    vi.spyOn(yearReviewApi, 'get').mockResolvedValue(makeReview());
    await open();

    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Li Wei 的 2026');
    expect(document.title).toBe('Li Wei 的 2026 - core-ai');
    expect(screen.getByRole('slider', { name: '2026 年的年轮，每根线是你来过的一天，一共 3 天' })).toBeTruthy();
    expect(text()).toContain('你常在夜深的时候打开对话框，问题一个接着一个。');
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('清风明月');
    expect(text()).toContain('愿二〇二七年灵感来得早些，夜晚留给你自己。');
    expect(screen.getByRole('link', { name: '趁 2026 还没走完，再聊几句' }).getAttribute('href')).toBe('/chat');

    fireEvent.click(screen.getByRole('button', { name: 'English' }));

    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Li Wei’s 2026');
    expect(text()).toContain('You often opened a chat late in the evening.');
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('清风明月');
    expect(text()).toContain('A light breeze and a bright moon');
  });

  it('looks ahead once the year is over', async () => {
    vi.setSystemTime(new Date(2026, 11, 31, 23, 59, 50));
    vi.spyOn(yearReviewApi, 'get').mockResolvedValue(makeReview());
    await open();
    expect(screen.getByRole('link', { name: '趁 2026 还没走完，再聊几句' })).toBeTruthy();

    await act(async () => { await vi.advanceTimersByTimeAsync(11_000); });

    expect(screen.getByRole('link', { name: '去聊几句' })).toBeTruthy();
  });

  it('waits for the personal letter and puts it in place', async () => {
    const letter = { ...makeReview().letter, zh: { sentence: '从菜单文案到短片画面，你总想先看看它长什么样。', wish: '愿你脑子里的画面，都能照原样落到屏幕上。' } };
    vi.spyOn(yearReviewApi, 'get').mockResolvedValue(makeReview({ letter_pending: true }));
    const ask = vi.spyOn(yearReviewApi, 'letter').mockResolvedValueOnce({ pending: true }).mockResolvedValueOnce({ pending: false, letter });
    await open();
    expect(text()).toContain('正在给你写这一年的一句话');
    expect(text()).not.toContain('你常在夜深的时候');
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('清风明月');

    await act(async () => { await vi.advanceTimersByTimeAsync(4100); });

    expect(text()).toContain('你总想先看看它长什么样');
    expect(text()).toContain('都能照原样落到屏幕上');
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    expect(ask).toHaveBeenCalledTimes(2);
  });

  it('shows the ready-made letter when the personal one takes too long, and still swaps it in', async () => {
    const letter = { ...makeReview().letter, zh: { sentence: '清晨的对话框里，常常能看到你。', wish: '愿 2027 年的早晨，都从一个好答案开始。' } };
    vi.spyOn(yearReviewApi, 'get').mockResolvedValue(makeReview({ letter_pending: true }));
    const ask = vi.spyOn(yearReviewApi, 'letter').mockResolvedValue({ pending: true });
    await open();

    await act(async () => { await vi.advanceTimersByTimeAsync(8100); });
    expect(text()).toContain('你常在夜深的时候打开对话框');

    ask.mockResolvedValue({ pending: false, letter });
    await act(async () => { await vi.advanceTimersByTimeAsync(2100); });
    expect(text()).toContain('清晨的对话框里');
  });

  it('keeps the ready-made letter when no other could be written', async () => {
    vi.spyOn(yearReviewApi, 'get').mockResolvedValue(makeReview({ letter_pending: true }));
    const ask = vi.spyOn(yearReviewApi, 'letter').mockResolvedValue({ pending: false, letter: null });
    await open();
    await act(async () => { await vi.advanceTimersByTimeAsync(2100); });

    expect(text()).toContain('你常在夜深的时候打开对话框');
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    expect(ask).toHaveBeenCalledTimes(1);
  });

  it('has a page for somebody who was never here', async () => {
    const { letter } = makeReview();
    vi.spyOn(yearReviewApi, 'get').mockResolvedValue(makeReview({
      days: [], messages: 0, conversations: 0, longest_streak: 0, busiest_day: null, latest_night: null, favourite_agent: null, letter: { ...letter, language: null },
    }));
    await open();

    expect(document.querySelector('figcaption')?.textContent).toBe('2026');
    expect(screen.queryByRole('list')).toBeNull();
    expect(screen.getByRole('heading', { level: 2 }).textContent).toBe('清风明月');
  });

  describe('pointing at the ring', () => {
    // 5 October is day 278 of 365: on the left, a little below the middle
    const angle = ((277.5 / 365) * 2 - 0.5) * Math.PI;
    const fifthOfOctober = { bubbles: true, clientX: 400 + Math.cos(angle) * 300, clientY: 400 + Math.sin(angle) * 300 };
    const caption = () => document.querySelector('figcaption')?.textContent;

    async function openRing() {
      vi.spyOn(yearReviewApi, 'get').mockResolvedValue(makeReview());
      await open();
      const ring = screen.getByRole('slider');
      vi.spyOn(ring, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 800, 800));
      return ring;
    }

    it('shows what a day was like for as long as a mouse is on it', async () => {
      const ring = await openRing();
      expect(caption()).toBe('3天你来过这里');

      fireEvent(ring, new PointerEvent('pointermove', { ...fifthOfOctober, pointerType: 'mouse' }));
      expect(caption()).toBe('62条写在十月五日');

      fireEvent.pointerLeave(ring, { pointerType: 'mouse' });
      expect(caption()).toBe('3天你来过这里');
    });

    it('keeps the day after a tap, but not when the finger goes on to scroll', async () => {
      const ring = await openRing();

      fireEvent(ring, new PointerEvent('pointerdown', { ...fifthOfOctober, pointerType: 'touch' }));
      fireEvent.pointerLeave(ring, { pointerType: 'touch' });
      expect(caption()).toBe('62条写在十月五日');

      fireEvent.pointerCancel(ring, { pointerType: 'touch' });
      expect(caption()).toBe('3天你来过这里');
    });
  });

  it('can be read day by day with the keyboard', async () => {
    vi.spyOn(yearReviewApi, 'get').mockResolvedValue(makeReview());
    await open();
    const ring = screen.getByRole('slider');
    const read = () => ring.getAttribute('aria-valuetext');
    expect(read()).toBe('3 天 你来过这里');

    fireEvent.keyDown(ring, { key: 'ArrowRight' });
    expect(read()).toBe('3 条 写在八月十三日');
    fireEvent.keyDown(ring, { key: 'ArrowRight' });
    expect(read()).toBe('40 条 写在八月十四日');
    fireEvent.keyDown(ring, { key: 'ArrowLeft' });
    fireEvent.keyDown(ring, { key: 'ArrowLeft' });
    expect(read()).toBe('3 条 写在八月十三日');

    fireEvent.blur(ring);
    expect(read()).toBe('3 天 你来过这里');
  });

  it('says that a year is not over yet, without offering to try again', async () => {
    vi.spyOn(yearReviewApi, 'get').mockRejectedValue(new ApiRequestError('not found', 404, 'YEAR_REVIEW_NOT_OPEN'));
    const { unmount } = await open('2027');
    expect(screen.getByRole('alert').textContent).toMatch(/12 月 27 日开放|opens on 27 December/);
    expect(screen.queryByRole('button')).toBeNull();
    unmount();

    await open('2025');
    expect(screen.getByRole('alert').textContent).toMatch(/最早的一份是 2026 年|first one is of 2026/);
  });

  it('offers another try when an older server does not know the page yet', async () => {
    vi.spyOn(yearReviewApi, 'get').mockRejectedValue(new ApiRequestError('not found', 404, 'PATH_NOT_FOUND'));
    await open();

    expect(screen.getByRole('button', { name: /再试一次|Try again/ })).toBeTruthy();
  });

  it('asks for nothing when the address names no year', async () => {
    const get = vi.spyOn(yearReviewApi, 'get');
    await open('soon');

    expect(get).not.toHaveBeenCalled();
  });

  it('can be tried again after a failure', async () => {
    const get = vi.spyOn(yearReviewApi, 'get').mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce(makeReview());
    await open();
    expect(screen.getByRole('alert')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /再试一次|Try again/ }));
    await act(async () => { await vi.advanceTimersByTimeAsync(0); });

    expect(get).toHaveBeenCalledTimes(2);
    expect(screen.getByRole('heading', { level: 1 }).textContent).toBe('Li Wei 的 2026');
  });
});

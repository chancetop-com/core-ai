import { act, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import NewYearGreeting from './NewYearGreeting';
import { wishHappyNewYear } from './newYearSeason';
import { setNewYearTheme } from './useNewYearTheme';

const slip = () => screen.getByRole('status').getAttribute('data-shown');
/** In steps, because the clock sets its next timer only after a render. */
const pass = (seconds: number) => {
  for (let step = 0; step < seconds; step += 1) act(() => vi.advanceTimersByTime(1000));
};

describe('NewYearGreeting', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    const saved = new Map<string, string>();
    vi.stubGlobal('localStorage', { getItem: (key: string) => saved.get(key) ?? null, setItem: (key: string, value: string) => { saved.set(key, value); } });
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it.each([
    ['New Year', new Date(2026, 11, 31, 23, 59, 0)],
    ['Chinese New Year', new Date(2027, 1, 5, 23, 59, 0)],
  ])('comes down at the midnight of %s and goes up again', (_, justBefore) => {
    vi.setSystemTime(justBefore);
    render(<NewYearGreeting />);
    pass(59);
    expect(slip()).toBe('false');

    pass(1);
    expect(slip()).toBe('true');
    expect(screen.getByRole('status').textContent).toContain('Happy New Year');

    pass(6);
    expect(slip()).toBe('false');
  });

  it('stays up when the computer slept through midnight', () => {
    vi.setSystemTime(new Date(2026, 11, 31, 23, 59, 0));
    render(<NewYearGreeting />);
    // timers stand still while a computer sleeps, the clock does not
    vi.setSystemTime(new Date(2027, 0, 1, 9, 0, 0));
    pass(61);

    expect(slip()).toBe('false');
  });

  it('is on time although the computer slept some hours before midnight', () => {
    vi.setSystemTime(new Date(2026, 11, 30, 9, 0, 0));
    render(<NewYearGreeting />);
    vi.setSystemTime(new Date(2026, 11, 31, 23, 59, 0));
    act(() => { document.dispatchEvent(new Event('visibilitychange')); });

    pass(61);

    expect(slip()).toBe('true');
  });

  it('does not come down because a page is opened after midnight', () => {
    vi.setSystemTime(new Date(2027, 1, 6, 0, 1, 0));
    render(<NewYearGreeting />);
    pass(61);

    expect(slip()).toBe('false');
  });

  it('answers a greeting, but only while the theme is on', () => {
    vi.setSystemTime(new Date(2027, 0, 2));
    render(<NewYearGreeting />);
    act(() => wishHappyNewYear());
    expect(slip()).toBe('true');

    act(() => setNewYearTheme(false));
    expect(screen.queryByRole('status')).toBeNull();
  });
});

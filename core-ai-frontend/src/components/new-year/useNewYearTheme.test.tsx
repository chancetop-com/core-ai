import { act, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { NEW_YEAR_THEME_KEY, followNewYearTheme, isNewYearThemeOn, setNewYearTheme, useNewYearTheme } from './useNewYearTheme';

function memoryStorage() {
  const store = new Map<string, string>();
  return {
    getItem: (key: string) => store.get(key) ?? null,
    setItem: (key: string, value: string) => { store.set(key, value); },
  };
}

function Theme() {
  const { on, offered, toggle } = useNewYearTheme();
  return <button type="button" onClick={toggle}>{`${on ? 'on' : 'off'}, ${offered ? 'offered' : 'not offered'}`}</button>;
}

const shown = () => screen.getByRole('button').textContent;
const press = () => act(() => screen.getByRole('button').click());

describe('useNewYearTheme', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 11, 29, 9));
    vi.stubGlobal('localStorage', memoryStorage());
    document.head.innerHTML = '<meta name="theme-color" content="#B88361" />';
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    document.documentElement.className = '';
  });

  it('is on during the season and can be turned off and on again', () => {
    render(<Theme />);
    expect(shown()).toBe('on, offered');
    expect(document.documentElement.className).toBe('new-year');

    press();
    expect(shown()).toBe('off, offered');
    expect(document.documentElement.className).toBe('');
    expect(document.querySelector('meta')?.getAttribute('content')).toBe('#B88361');

    press();
    expect(shown()).toBe('on, offered');
    expect(document.querySelector('meta')?.getAttribute('content')).toBe('#7A1813');
  });

  it('stays off for the rest of the season', () => {
    setNewYearTheme(false);

    vi.setSystemTime(new Date(2027, 1, 10));

    expect(isNewYearThemeOn()).toBe(false);
  });

  it('begins and ends with the calendar while a page stays open', () => {
    vi.setSystemTime(new Date(2026, 11, 26, 23, 59, 50));
    render(<Theme />);
    expect(shown()).toBe('off, not offered');
    act(() => vi.advanceTimersByTime(31_000));
    expect(shown()).toBe('on, offered');

    vi.setSystemTime(new Date(2027, 1, 20, 23, 59, 50));
    act(() => vi.advanceTimersByTime(31_000));
    expect(shown()).toBe('off, not offered');
    expect(document.documentElement.className).toBe('');
  });

  it('cannot be turned on outside the season', () => {
    vi.setSystemTime(new Date(2027, 2, 1));
    setNewYearTheme(true);

    expect(isNewYearThemeOn()).toBe(false);
    expect(document.documentElement.className).toBe('');
  });

  it('still switches when the browser stores nothing', () => {
    vi.stubGlobal('localStorage', {
      getItem: () => { throw new Error('denied'); },
      setItem: () => { throw new Error('denied'); },
    });
    render(<Theme />);

    press();
    expect(shown()).toBe('off, offered');
    press();
    expect(shown()).toBe('on, offered');
  });

  it('switches although an older choice can no longer be replaced', () => {
    vi.stubGlobal('localStorage', { getItem: () => 'on', setItem: () => { throw new Error('full'); } });
    render(<Theme />);

    press();

    expect(shown()).toBe('off, offered');
    vi.stubGlobal('localStorage', memoryStorage());
    act(() => setNewYearTheme(true));
  });

  it('catches up with a change that nobody was watching', () => {
    document.documentElement.className = 'new-year';
    localStorage.setItem(NEW_YEAR_THEME_KEY, 'off');

    render(<Theme />);

    expect(document.documentElement.className).toBe('');
  });

  it('leaves a page that shows nothing of the theme on time as well', () => {
    vi.setSystemTime(new Date(2027, 1, 20, 23, 59, 50));
    followNewYearTheme();
    expect(document.documentElement.className).toBe('new-year');

    vi.advanceTimersByTime(31_000);

    expect(document.documentElement.className).toBe('');
  });

  it('follows what is chosen in another tab', () => {
    render(<Theme />);

    localStorage.setItem(NEW_YEAR_THEME_KEY, 'off');
    act(() => { window.dispatchEvent(new Event('storage')); });

    expect(shown()).toBe('off, offered');
  });
});

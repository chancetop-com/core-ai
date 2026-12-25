import { act, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  CHRISTMAS_STORAGE_KEY,
  hasChristmasKeyword,
  isChristmasSeason,
  setChristmasEnabled,
  triggerChristmasBurst,
  useChristmasTheme,
} from './useChristmasTheme';
import ChristmasSnowfall from '../components/christmas/ChristmasSnowfall';
import { ChristmasGreetingBanner, ChristmasUsageGift } from '../components/christmas/ChristmasForYouWidgets';
import { ChristmasSidebarCard } from '../components/christmas/ChristmasDecorations';

function createMemoryStorage() {
  const store = new Map<string, string>();
  return {
    getItem: (key: string) => store.get(key) ?? null,
    setItem: (key: string, value: string) => {
      store.set(key, value);
    },
    removeItem: (key: string) => {
      store.delete(key);
    },
    clear: () => {
      store.clear();
    },
  };
}

function ThemeConsumer({ id }: { id: string }) {
  const { enabled, toggle } = useChristmasTheme();
  return (
    <button type="button" data-testid={id} onClick={toggle}>
      {enabled ? 'on' : 'off'}
    </button>
  );
}

describe('useChristmasTheme', () => {
  beforeEach(() => {
    vi.stubGlobal('localStorage', createMemoryStorage());
    document.documentElement.classList.remove('christmas');
    document.head.innerHTML = '<link rel="icon" href="/favicon.svg" /><meta name="theme-color" content="#B88361" />';
  });

  afterEach(() => {
    document.documentElement.classList.remove('christmas');
  });

  it('detects the seasonal Christmas date window accurately', () => {
    expect(isChristmasSeason(new Date(2026, 11, 14))).toBe(false);
    expect(isChristmasSeason(new Date(2026, 11, 15))).toBe(true);
    expect(isChristmasSeason(new Date(2026, 11, 25))).toBe(true);
    expect(isChristmasSeason(new Date(2027, 0, 3))).toBe(true);
    expect(isChristmasSeason(new Date(2027, 0, 4))).toBe(false);
  });

  it('matches English, Chinese, and emoji holiday keywords', () => {
    expect(hasChristmasKeyword('Merry Christmas everyone!')).toBe(true);
    expect(hasChristmasKeyword('祝大家圣诞快乐')).toBe(true);
    expect(hasChristmasKeyword('平安夜好')).toBe(true);
    expect(hasChristmasKeyword('Let us celebrate 🎄')).toBe(true);
    expect(hasChristmasKeyword('Please review this pull request')).toBe(false);
  });

  it('syncs class, favicon, storage, and sibling consumers when toggled', () => {
    setChristmasEnabled(true);
    render(
      <>
        <ThemeConsumer id="a" />
        <ThemeConsumer id="b" />
      </>,
    );

    expect(screen.getByTestId('a').textContent).toBe('on');
    expect(screen.getByTestId('b').textContent).toBe('on');
    expect(document.documentElement.classList.contains('christmas')).toBe(true);
    expect(document.querySelector('link[rel="icon"]')?.getAttribute('href')).toBe('/favicon-christmas.svg');

    fireEvent.click(screen.getByTestId('a'));

    expect(screen.getByTestId('a').textContent).toBe('off');
    expect(screen.getByTestId('b').textContent).toBe('off');
    expect(localStorage.getItem(CHRISTMAS_STORAGE_KEY)).toBe('off');
    expect(document.documentElement.classList.contains('christmas')).toBe(false);
    expect(document.querySelector('link[rel="icon"]')?.getAttribute('href')).toBe('/favicon.svg');
  });

  it('shows a holiday toast when a celebration burst is triggered while enabled', () => {
    setChristmasEnabled(true);
    render(<ChristmasSnowfall />);

    act(() => {
      triggerChristmasBurst('Ho ho ho! Festive test!');
    });

    expect(screen.getByRole('status').textContent).toContain('Ho ho ho! Festive test!');
  });

  it('unwraps holiday usage metrics on click', () => {
    setChristmasEnabled(true);
    render(
      <ChristmasUsageGift
        tokenUsage={{
          total_input_tokens: 7000,
          total_output_tokens: 3600,
          total_tokens: 10600,
          total_cached_tokens: 0,
          total_cost_usd: 0.42,
          daily: [],
        }}
      />,
    );

    fireEvent.click(screen.getByRole('button', { name: /Unwrap your Holiday AI Usage Gift/i }));

    expect(screen.getByText('Holiday Usage Wrapped')).toBeTruthy();
    expect(screen.getByText('Letters to Santa')).toBeTruthy();
    expect(screen.getByText('Elves’ Hot Cocoas')).toBeTruthy();
  });

  it('allows turning off Christmas mode directly from the sidebar card and greeting banner', () => {
    setChristmasEnabled(true);
    const sidebar = render(<ChristmasSidebarCard collapsed={false} />);
    fireEvent.click(screen.getByRole('button', { name: 'Use normal theme' }));
    expect(localStorage.getItem(CHRISTMAS_STORAGE_KEY)).toBe('off');
    expect(document.documentElement.classList.contains('christmas')).toBe(false);
    sidebar.unmount();

    setChristmasEnabled(true);
    render(<ChristmasGreetingBanner displayName="Admin" />);
    fireEvent.click(screen.getByRole('button', { name: /Use Normal Theme/i }));
    expect(localStorage.getItem(CHRISTMAS_STORAGE_KEY)).toBe('off');
    expect(document.documentElement.classList.contains('christmas')).toBe(false);
  });
});

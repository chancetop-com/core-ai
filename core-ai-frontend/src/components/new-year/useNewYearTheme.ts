import { useSyncExternalStore } from 'react';
import { isNewYearSeason } from './newYearSeason';

export const NEW_YEAR_THEME_KEY = 'new-year-theme';
const CHANGE_EVENT = 'core-ai-new-year-theme-change';
const CLOCK_TICK_MS = 30_000;
const BROWSER_BAR = { normal: '#B88361', newYear: '#7A1813' };

// used when the browser refuses to store a choice, so the switch still works until the page is closed
let unstoredChoice: 'on' | 'off' | null = null;

function choice(): string | null {
  if (unstoredChoice) return unstoredChoice;
  try {
    return window.localStorage.getItem(NEW_YEAR_THEME_KEY);
  } catch {
    return null;
  }
}

/** On for everybody while the season lasts, except for those who turned it off. */
export function isNewYearThemeOn(): boolean {
  return isNewYearSeason() && choice() !== 'off';
}

function applyNewYearLook(): void {
  const on = isNewYearThemeOn();
  document.documentElement.classList.toggle('new-year', on);
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', on ? BROWSER_BAR.newYear : BROWSER_BAR.normal);
}

export function setNewYearTheme(on: boolean): void {
  const chosen = on ? 'on' : 'off';
  try {
    window.localStorage.setItem(NEW_YEAR_THEME_KEY, chosen);
    unstoredChoice = null;
  } catch {
    unstoredChoice = chosen;
  }
  applyNewYearLook();
  window.dispatchEvent(new Event(CHANGE_EVENT));
}

const listeners = new Set<() => void>();
let stopWatching: (() => void) | null = null;

/** Follows other tabs, and the calendar: a page left open overnight changes with the date. */
function watch(): () => void {
  const refresh = () => {
    applyNewYearLook();
    listeners.forEach(listener => listener());
  };
  const refreshWhenVisible = () => {
    if (!document.hidden) refresh();
  };
  // whoever was not watching until now may have missed a change
  applyNewYearLook();
  const clock = window.setInterval(refresh, CLOCK_TICK_MS);
  window.addEventListener(CHANGE_EVENT, refresh);
  window.addEventListener('storage', refresh);
  document.addEventListener('visibilitychange', refreshWhenVisible);
  return () => {
    window.clearInterval(clock);
    window.removeEventListener(CHANGE_EVENT, refresh);
    window.removeEventListener('storage', refresh);
    document.removeEventListener('visibilitychange', refreshWhenVisible);
  };
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  stopWatching ??= watch();
  return () => {
    listeners.delete(listener);
    if (listeners.size === 0) {
      stopWatching?.();
      stopWatching = null;
    }
  };
}

/** Puts the look on the page and keeps it up to date for as long as the page is open, whatever is shown on it. */
export function followNewYearTheme(): void {
  subscribe(() => {});
}

const inSeason = () => isNewYearSeason();
const toggle = () => setNewYearTheme(!isNewYearThemeOn());

/** Whether the theme is shown, and whether there is a season at all in which it can be switched on. */
export function useNewYearTheme() {
  const on = useSyncExternalStore(subscribe, isNewYearThemeOn);
  const offered = useSyncExternalStore(subscribe, inSeason);
  return { on, offered, toggle };
}

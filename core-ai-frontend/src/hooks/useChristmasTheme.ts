import { useCallback, useEffect, useState } from 'react';

export const CHRISTMAS_STORAGE_KEY = 'christmas-theme';
export const CHRISTMAS_CHANGE_EVENT = 'core-ai-christmas-change';
export const CHRISTMAS_BURST_EVENT = 'core-ai-christmas-burst';

const DEFAULT_FAVICON = '/favicon.svg';
const CHRISTMAS_FAVICON = '/favicon-christmas.svg';
const DEFAULT_THEME_COLOR = '#B88361';
const CHRISTMAS_THEME_COLOR = '#C81E3A';

const CHRISTMAS_KEYWORD_PATTERN =
  /merry\s+christmas|happy\s+holidays|xmas|santa\s+claus|圣诞|平安夜|🎄|🎅|🎁|⛄|❄️/i;

export function isChristmasSeason(date: Date = new Date()): boolean {
  const month = date.getMonth();
  const day = date.getDate();
  return (month === 11 && day >= 15) || (month === 0 && day <= 3);
}

function readStoredPreference(): 'on' | 'off' | null {
  try {
    if (typeof window === 'undefined' || typeof window.localStorage?.getItem !== 'function') {
      return null;
    }
    const saved = window.localStorage.getItem(CHRISTMAS_STORAGE_KEY);
    if (saved === 'on' || saved === 'off') return saved;
    return null;
  } catch {
    return null;
  }
}

function writeStoredPreference(enabled: boolean): void {
  try {
    if (typeof window === 'undefined' || typeof window.localStorage?.setItem !== 'function') {
      return;
    }
    window.localStorage.setItem(CHRISTMAS_STORAGE_KEY, enabled ? 'on' : 'off');
  } catch {
    // ignore storage quota or disabled storage errors
  }
}

export function getChristmasEnabled(date: Date = new Date()): boolean {
  const saved = readStoredPreference();
  if (saved === 'on') return true;
  if (saved === 'off') return false;
  return isChristmasSeason(date);
}

export function applyChristmasDocumentState(enabled: boolean): void {
  if (typeof document === 'undefined') return;
  document.documentElement.classList.toggle('christmas', enabled);
  const icon = document.querySelector<HTMLLinkElement>('link[rel="icon"]');
  if (icon) {
    const targetHref = enabled ? CHRISTMAS_FAVICON : DEFAULT_FAVICON;
    if (icon.getAttribute('href') !== targetHref) {
      icon.setAttribute('href', targetHref);
    }
  }
  const themeColor = document.querySelector<HTMLMetaElement>('meta[name="theme-color"]');
  if (themeColor) {
    themeColor.setAttribute('content', enabled ? CHRISTMAS_THEME_COLOR : DEFAULT_THEME_COLOR);
  }
}

export function setChristmasEnabled(enabled: boolean): void {
  writeStoredPreference(enabled);
  applyChristmasDocumentState(enabled);
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent<boolean>(CHRISTMAS_CHANGE_EVENT, { detail: enabled }));
  }
}

export function triggerChristmasBurst(message?: string): void {
  if (typeof window === 'undefined') return;
  window.dispatchEvent(new CustomEvent<{ message?: string }>(CHRISTMAS_BURST_EVENT, {
    detail: { message },
  }));
}

export function hasChristmasKeyword(text: string): boolean {
  return CHRISTMAS_KEYWORD_PATTERN.test(text);
}

export function useChristmasTheme() {
  const [enabled, setEnabledState] = useState<boolean>(() => getChristmasEnabled());

  useEffect(() => {
    applyChristmasDocumentState(enabled);
  }, [enabled]);

  useEffect(() => {
    const handleChange = (event: Event) => {
      const custom = event as CustomEvent<boolean>;
      if (typeof custom.detail === 'boolean') {
        setEnabledState(custom.detail);
      } else {
        setEnabledState(getChristmasEnabled());
      }
    };
    const handleStorage = (event: StorageEvent) => {
      if (event.key === CHRISTMAS_STORAGE_KEY) {
        setEnabledState(getChristmasEnabled());
      }
    };
    window.addEventListener(CHRISTMAS_CHANGE_EVENT, handleChange);
    window.addEventListener('storage', handleStorage);
    return () => {
      window.removeEventListener(CHRISTMAS_CHANGE_EVENT, handleChange);
      window.removeEventListener('storage', handleStorage);
    };
  }, []);

  const setEnabled = useCallback((next: boolean) => {
    setEnabledState(next);
    setChristmasEnabled(next);
  }, []);

  const toggle = useCallback(() => {
    setChristmasEnabled(!getChristmasEnabled());
  }, []);

  return {
    enabled,
    setEnabled,
    toggle,
    triggerBurst: triggerChristmasBurst,
  };
}

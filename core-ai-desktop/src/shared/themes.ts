/**
 * Studio theme catalog shared between Electron main (window background & nativeTheme sync) and the
 * renderer (CSS token switching & Settings Appearance gallery).
 */
export type ThemeMode = 'light' | 'dark';

export type ThemeId =
  | 'warm-paper'
  | 'crisp-mist'
  | 'sage-atelier'
  | 'sandstone-rose'
  | 'obsidian'
  | 'midnight-arctic'
  | 'warm-espresso'
  | 'pine-night';

export interface ThemeSpec {
  id: ThemeId;
  name: string;
  subtitle: string;
  mode: ThemeMode;
  windowBg: string;
  sidebarBg: string;
  surfaceBg: string;
  accent: string;
  userBubble: string;
  border: string;
  text: string;
}

export const DEFAULT_LIGHT_THEME: ThemeId = 'warm-paper';
export const DEFAULT_DARK_THEME: ThemeId = 'obsidian';

export const STUDIO_THEMES: readonly ThemeSpec[] = [
  {
    id: 'warm-paper',
    name: 'Warm Paper',
    subtitle: 'Warm alabaster · royal ink',
    mode: 'light',
    windowBg: '#FAF8F4',
    sidebarBg: '#F2EEE6',
    surfaceBg: '#FFFFFF',
    accent: '#1F55D6',
    userBubble: '#E8EEFC',
    border: '#E5DFD3',
    text: '#1B1D21',
  },
  {
    id: 'crisp-mist',
    name: 'Crisp Mist',
    subtitle: 'Scandinavian cool · cobalt',
    mode: 'light',
    windowBg: '#F8FAFC',
    sidebarBg: '#EEF2F6',
    surfaceBg: '#FFFFFF',
    accent: '#0047C2',
    userBubble: '#E0EBFE',
    border: '#DCE3EC',
    text: '#161B22',
  },
  {
    id: 'sage-atelier',
    name: 'Sage Atelier',
    subtitle: 'Low-glare sage · forest',
    mode: 'light',
    windowBg: '#F3F6F0',
    sidebarBg: '#E8EDE3',
    surfaceBg: '#FAFBF9',
    accent: '#1C6446',
    userBubble: '#DBE9DC',
    border: '#D6DFD0',
    text: '#18211C',
  },
  {
    id: 'sandstone-rose',
    name: 'Sandstone Rose',
    subtitle: 'Warm parchment · terracotta',
    mode: 'light',
    windowBg: '#FBF5F1',
    sidebarBg: '#F4E9E2',
    surfaceBg: '#FFFDFB',
    accent: '#A24425',
    userBubble: '#F8E2D8',
    border: '#E8D9CF',
    text: '#231916',
  },
  {
    id: 'obsidian',
    name: 'Obsidian',
    subtitle: 'Neutral graphite · steel blue',
    mode: 'dark',
    windowBg: '#111317',
    sidebarBg: '#15181D',
    surfaceBg: '#1B1F27',
    accent: '#86AEE8',
    userBubble: '#243152',
    border: '#272D38',
    text: '#E6EAF0',
  },
  {
    id: 'midnight-arctic',
    name: 'Midnight Arctic',
    subtitle: 'Nordic night · glacier blue',
    mode: 'dark',
    windowBg: '#0E141E',
    sidebarBg: '#121A26',
    surfaceBg: '#182232',
    accent: '#6CC4F5',
    userBubble: '#163A56',
    border: '#243247',
    text: '#E6EEF8',
  },
  {
    id: 'warm-espresso',
    name: 'Warm Espresso',
    subtitle: 'Roasted cocoa · warm amber',
    mode: 'dark',
    windowBg: '#161311',
    sidebarBg: '#1C1815',
    surfaceBg: '#231E1A',
    accent: '#D8A27E',
    userBubble: '#402C20',
    border: '#332A24',
    text: '#EFE9E3',
  },
  {
    id: 'pine-night',
    name: 'Pine Night',
    subtitle: 'Deep forest · emerald mint',
    mode: 'dark',
    windowBg: '#0F1614',
    sidebarBg: '#131C19',
    surfaceBg: '#192420',
    accent: '#5FD3A5',
    userBubble: '#1B4033',
    border: '#253630',
    text: '#E5F0EB',
  },
] as const;

const BY_ID = new Map<string, ThemeSpec>(STUDIO_THEMES.map((theme) => [theme.id, theme]));

export function isThemeId(value: unknown): value is ThemeId {
  return typeof value === 'string' && BY_ID.has(value);
}

export function themeById(value: unknown): ThemeSpec {
  if (typeof value === 'string') {
    const match = BY_ID.get(value);
    if (match) return match;
  }
  return BY_ID.get(DEFAULT_DARK_THEME)!;
}

export function normalizeLightThemeId(value: unknown): ThemeId {
  if (isThemeId(value) && themeById(value).mode === 'light') return value;
  return DEFAULT_LIGHT_THEME;
}

export function normalizeDarkThemeId(value: unknown): ThemeId {
  if (isThemeId(value) && themeById(value).mode === 'dark') return value;
  return DEFAULT_DARK_THEME;
}

export function resolveEffectiveTheme(options: {
  colorScheme?: unknown;
  theme?: unknown;
  lastLightTheme?: unknown;
  lastDarkTheme?: unknown;
  systemPrefersDark: boolean;
}): ThemeSpec {
  const scheme = options.colorScheme === 'light' || options.colorScheme === 'dark' ? options.colorScheme : 'system';
  if (scheme === 'system') {
    const id = options.systemPrefersDark
      ? normalizeDarkThemeId(options.lastDarkTheme ?? (isThemeId(options.theme) && themeById(options.theme).mode === 'dark' ? options.theme : undefined))
      : normalizeLightThemeId(options.lastLightTheme ?? (isThemeId(options.theme) && themeById(options.theme).mode === 'light' ? options.theme : undefined));
    return themeById(id);
  }
  if (isThemeId(options.theme) && themeById(options.theme).mode === scheme) {
    return themeById(options.theme);
  }
  const fallback = scheme === 'dark'
    ? normalizeDarkThemeId(options.lastDarkTheme)
    : normalizeLightThemeId(options.lastLightTheme);
  return themeById(fallback);
}

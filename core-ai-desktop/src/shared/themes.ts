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
    subtitle: 'Alabaster · charcoal ink',
    mode: 'light',
    windowBg: '#FBFAF7',
    sidebarBg: '#F4F2ED',
    surfaceBg: '#FFFFFF',
    accent: '#3A5FA8',
    userBubble: '#F0EDE6',
    border: '#E5E2DA',
    text: '#1F1E1B',
  },
  {
    id: 'crisp-mist',
    name: 'Crisp Mist',
    subtitle: 'Cool mist · slate ink',
    mode: 'light',
    windowBg: '#FBFCFD',
    sidebarBg: '#F3F5F7',
    surfaceBg: '#FFFFFF',
    accent: '#2F62B5',
    userBubble: '#EDF1F5',
    border: '#DFE4EA',
    text: '#191C20',
  },
  {
    id: 'sage-atelier',
    name: 'Sage Atelier',
    subtitle: 'Soft sage · forest ink',
    mode: 'light',
    windowBg: '#F9FAF7',
    sidebarBg: '#EFF2EC',
    surfaceBg: '#FFFFFF',
    accent: '#2B6A4B',
    userBubble: '#E8EEE5',
    border: '#DAE2D6',
    text: '#1B211D',
  },
  {
    id: 'sandstone-rose',
    name: 'Sandstone Rose',
    subtitle: 'Parchment · warm clay',
    mode: 'light',
    windowBg: '#FCF9F7',
    sidebarBg: '#F6F0EC',
    surfaceBg: '#FFFFFF',
    accent: '#A04C30',
    userBubble: '#F4EAE4',
    border: '#E8DDD6',
    text: '#241C19',
  },
  {
    id: 'obsidian',
    name: 'Obsidian',
    subtitle: 'Neutral graphite · crisp ivory',
    mode: 'dark',
    windowBg: '#17181A',
    sidebarBg: '#121314',
    surfaceBg: '#1F2123',
    accent: '#8FB3E8',
    userBubble: '#2A2C2F',
    border: '#2B2D31',
    text: '#ECEDEE',
  },
  {
    id: 'midnight-arctic',
    name: 'Midnight Arctic',
    subtitle: 'Nordic night · glacier',
    mode: 'dark',
    windowBg: '#111823',
    sidebarBg: '#0D131C',
    surfaceBg: '#19222F',
    accent: '#78BFEA',
    userBubble: '#223044',
    border: '#243144',
    text: '#E8EEF6',
  },
  {
    id: 'warm-espresso',
    name: 'Warm Espresso',
    subtitle: 'Roasted cocoa · warm sand',
    mode: 'dark',
    windowBg: '#1A1715',
    sidebarBg: '#141210',
    surfaceBg: '#231F1C',
    accent: '#D9A582',
    userBubble: '#322B26',
    border: '#322B26',
    text: '#EFEAE5',
  },
  {
    id: 'pine-night',
    name: 'Pine Night',
    subtitle: 'Deep forest · emerald',
    mode: 'dark',
    windowBg: '#121917',
    sidebarBg: '#0E1412',
    surfaceBg: '#1A2320',
    accent: '#6CCBA4',
    userBubble: '#24322D',
    border: '#25332E',
    text: '#E7EFEB',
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

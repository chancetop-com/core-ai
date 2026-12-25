/**
 * Renderer studio-theme controller and Settings Appearance gallery.
 * Keeps `data-theme` and `data-mode` on `<html>` synchronized with main-process settings and OS
 * dark-mode changes when `colorScheme === 'system'`.
 */
import {
  DEFAULT_DARK_THEME,
  DEFAULT_LIGHT_THEME,
  STUDIO_THEMES,
  isThemeId,
  normalizeDarkThemeId,
  normalizeLightThemeId,
  resolveEffectiveTheme,
  themeById,
  type ThemeId,
  type ThemeSpec,
} from '../shared/themes';

export { STUDIO_THEMES, themeById, type ThemeId, type ThemeSpec };

export interface ThemeSettingsState {
  colorScheme: 'system' | 'light' | 'dark';
  theme: ThemeId | null;
  lastLightTheme: ThemeId;
  lastDarkTheme: ThemeId;
}

const current: ThemeSettingsState = {
  colorScheme: 'system',
  theme: null,
  lastLightTheme: DEFAULT_LIGHT_THEME,
  lastDarkTheme: DEFAULT_DARK_THEME,
};

let activeSpec: ThemeSpec = themeById(DEFAULT_DARK_THEME);
let systemMedia: MediaQueryList | null = null;
const listeners = new Set<(spec: ThemeSpec) => void>();

function systemPrefersDark(): boolean {
  return window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? false;
}

export function getActiveTheme(): ThemeSpec {
  return activeSpec;
}

export function getThemeState(): ThemeSettingsState {
  return { ...current };
}

export function subscribeThemeChange(fn: (spec: ThemeSpec) => void): () => void {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

function applyToDocument(): void {
  const resolved = resolveEffectiveTheme({
    colorScheme: current.colorScheme,
    theme: current.theme,
    lastLightTheme: current.lastLightTheme,
    lastDarkTheme: current.lastDarkTheme,
    systemPrefersDark: systemPrefersDark(),
  });
  activeSpec = resolved;
  const root = document.documentElement;
  root.dataset.theme = resolved.id;
  root.dataset.mode = resolved.mode;
  for (const fn of listeners) fn(resolved);
}

export function initThemeRuntime(): void {
  if (!systemMedia && typeof window.matchMedia === 'function') {
    systemMedia = window.matchMedia('(prefers-color-scheme: dark)');
    systemMedia.addEventListener('change', () => {
      if (current.colorScheme === 'system') applyToDocument();
    });
  }
  applyToDocument();
}

export function syncThemeFromSettings(settings: Record<string, unknown> | null | undefined): ThemeSpec {
  const scheme = settings?.colorScheme === 'light' || settings?.colorScheme === 'dark' ? settings.colorScheme : 'system';
  current.colorScheme = scheme;
  current.theme = isThemeId(settings?.theme) ? settings.theme : null;
  current.lastLightTheme = normalizeLightThemeId(settings?.lastLightTheme ?? (current.theme && themeById(current.theme).mode === 'light' ? current.theme : undefined));
  current.lastDarkTheme = normalizeDarkThemeId(settings?.lastDarkTheme ?? (current.theme && themeById(current.theme).mode === 'dark' ? current.theme : undefined));
  applyToDocument();
  return activeSpec;
}

export async function selectStudioTheme(
  id: ThemeId,
  persist: (patch: Record<string, unknown>) => Promise<unknown>,
): Promise<ThemeSpec> {
  const spec = themeById(id);
  current.theme = spec.id;
  current.colorScheme = spec.mode;
  if (spec.mode === 'light') current.lastLightTheme = spec.id;
  else current.lastDarkTheme = spec.id;
  applyToDocument();
  await persist({
    colorScheme: spec.mode,
    theme: spec.id,
    lastLightTheme: current.lastLightTheme,
    lastDarkTheme: current.lastDarkTheme,
  });
  return activeSpec;
}

export async function setFollowSystemTheme(
  follow: boolean,
  persist: (patch: Record<string, unknown>) => Promise<unknown>,
): Promise<ThemeSpec> {
  if (follow) {
    current.colorScheme = 'system';
    applyToDocument();
    await persist({
      colorScheme: 'system',
      lastLightTheme: current.lastLightTheme,
      lastDarkTheme: current.lastDarkTheme,
    });
    return activeSpec;
  }
  return selectStudioTheme(activeSpec.id, persist);
}

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function buildThemeThumb(spec: ThemeSpec): HTMLElement {
  const thumb = el('div', 'theme-thumb');
  thumb.style.background = spec.windowBg;
  thumb.style.borderColor = spec.border;

  const side = el('div', 'theme-thumb-side');
  side.style.background = spec.sidebarBg;
  side.style.borderRightColor = spec.border;
  const dots = el('div', 'theme-thumb-dots');
  for (const color of ['#ff5f57', '#febc2e', '#28c840']) {
    const dot = el('span');
    dot.style.background = color;
    dots.append(dot);
  }
  side.append(dots);
  for (let i = 0; i < 3; i += 1) {
    const bar = el('span', 'theme-thumb-bar');
    bar.style.background = i === 0 ? spec.accent : spec.text;
    bar.style.opacity = i === 0 ? '0.65' : '0.18';
    bar.style.width = i === 0 ? '78%' : i === 1 ? '62%' : '48%';
    side.append(bar);
  }

  const main = el('div', 'theme-thumb-main');
  const userBubble = el('div', 'theme-thumb-bubble');
  userBubble.style.background = spec.userBubble;
  const lines = el('div', 'theme-thumb-lines');
  for (const width of ['86%', '68%', '52%']) {
    const line = el('span');
    line.style.background = spec.text;
    line.style.width = width;
    lines.append(line);
  }
  const composer = el('div', 'theme-thumb-composer');
  composer.style.background = spec.surfaceBg;
  composer.style.borderColor = spec.border;
  const send = el('span', 'theme-thumb-send');
  send.style.background = spec.text;
  composer.append(send);

  main.append(userBubble, lines, composer);
  thumb.append(side, main);
  return thumb;
}

export function renderAppearanceGallery(
  persist: (patch: Record<string, unknown>) => Promise<unknown>,
  onNotify?: (message: string) => void,
): HTMLElement {
  const root = el('div', 'appearance-gallery');
  const cards = new Map<ThemeId, HTMLButtonElement>();
  const modeButtons = new Map<'system' | 'light' | 'dark', HTMLButtonElement>();

  const refreshActive = (): void => {
    for (const [id, card] of cards) {
      card.classList.toggle('active', activeSpec.id === id);
      card.setAttribute('aria-pressed', String(activeSpec.id === id));
    }
    for (const [mode, btn] of modeButtons) {
      btn.classList.toggle('active', current.colorScheme === mode);
      btn.setAttribute('aria-pressed', String(current.colorScheme === mode));
    }
  };

  const modeRow = el('div', 'appearance-mode-row');
  const modeMeta = el('div', 'form-row-meta');
  modeMeta.append(
    el('div', 'form-row-label', 'Color mode'),
    el('div', 'form-row-desc', 'Follow your OS appearance or pin a light or dark theme.'),
  );
  const seg = el('div', 'segmented');
  for (const [mode, label] of [['system', 'System'], ['light', 'Light'], ['dark', 'Dark']] as const) {
    const btn = el('button', current.colorScheme === mode ? 'active' : undefined, label) as HTMLButtonElement;
    btn.type = 'button';
    btn.onclick = async () => {
      try {
        if (mode === 'system') {
          await setFollowSystemTheme(true, persist);
          onNotify?.('Following system appearance');
        } else {
          const targetId = mode === 'light' ? current.lastLightTheme : current.lastDarkTheme;
          const spec = await selectStudioTheme(targetId, persist);
          onNotify?.(`Theme: ${spec.name}`);
        }
        refreshActive();
      } catch {
        onNotify?.('Could not update color mode');
      }
    };
    modeButtons.set(mode, btn);
    seg.append(btn);
  }
  modeRow.append(modeMeta, seg);
  root.append(modeRow);

  for (const [heading, mode] of [['Light', 'light'], ['Dark', 'dark']] as const) {
    root.append(el('div', 'theme-group-label', heading));
    const grid = el('div', 'theme-grid');
    for (const spec of STUDIO_THEMES.filter((t) => t.mode === mode)) {
      const card = el('button', `theme-card${activeSpec.id === spec.id ? ' active' : ''}`) as HTMLButtonElement;
      card.type = 'button';
      card.dataset.themeId = spec.id;
      card.append(buildThemeThumb(spec));
      const meta = el('div', 'theme-card-meta');
      meta.append(el('div', 'theme-card-name', spec.name));
      meta.append(el('div', 'theme-card-sub', spec.subtitle));
      card.append(meta);
      card.onclick = async () => {
        try {
          await selectStudioTheme(spec.id, persist);
          refreshActive();
          onNotify?.(`Theme: ${spec.name}`);
        } catch {
          onNotify?.('Could not switch theme');
        }
      };
      cards.set(spec.id, card);
      grid.append(card);
    }
    root.append(grid);
  }

  return root;
}

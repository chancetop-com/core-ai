import test from 'node:test';
import assert from 'node:assert/strict';
import themesModule from '../dist/test/themes.js';

const {
  DEFAULT_DARK_THEME,
  DEFAULT_LIGHT_THEME,
  STUDIO_THEMES,
  isThemeId,
  resolveEffectiveTheme,
  themeById,
} = themesModule;

test('studio theme catalog ships 4 light and 4 dark themes with valid hex colors', () => {
  const light = STUDIO_THEMES.filter((t) => t.mode === 'light');
  const dark = STUDIO_THEMES.filter((t) => t.mode === 'dark');
  assert.equal(light.length, 4);
  assert.equal(dark.length, 4);
  for (const theme of STUDIO_THEMES) {
    assert.equal(isThemeId(theme.id), true);
    assert.match(theme.windowBg, /^#[0-9A-Fa-f]{6}$/);
    assert.match(theme.accent, /^#[0-9A-Fa-f]{6}$/);
  }
});

test('resolveEffectiveTheme follows system mode with remembered light and dark choices', () => {
  const dark = resolveEffectiveTheme({
    colorScheme: 'system',
    lastLightTheme: 'sage-atelier',
    lastDarkTheme: 'warm-espresso',
    systemPrefersDark: true,
  });
  assert.equal(dark.id, 'warm-espresso');

  const light = resolveEffectiveTheme({
    colorScheme: 'system',
    lastLightTheme: 'sage-atelier',
    lastDarkTheme: 'warm-espresso',
    systemPrefersDark: false,
  });
  assert.equal(light.id, 'sage-atelier');
});

test('resolveEffectiveTheme falls back cleanly when explicit theme mismatches colorScheme', () => {
  const resolved = resolveEffectiveTheme({
    colorScheme: 'light',
    theme: 'obsidian',
    lastLightTheme: 'sandstone-rose',
    systemPrefersDark: true,
  });
  assert.equal(resolved.id, 'sandstone-rose');
  assert.equal(themeById('unknown-id').id, DEFAULT_DARK_THEME);
  assert.equal(DEFAULT_LIGHT_THEME, 'warm-paper');
});

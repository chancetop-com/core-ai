import { CHAT_BACKGROUND_SCHEME } from './protocolSchemes';

export const DEFAULT_CHAT_BACKGROUND_OPACITY = 60;
export const DEFAULT_CHAT_MESSAGE_OPACITY = 80;
export const CHAT_BACKGROUND_DEFAULTS_VERSION = 2;
const LEGACY_CHAT_BACKGROUND_DEFAULT_OPACITY = 25;
export const CHAT_BACKGROUND_EXTENSIONS = ['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'avif'] as const;
const CHAT_BACKGROUND_FILE = /^chat-background-\d+\.(png|jpe?g|gif|webp|bmp|avif)$/;

function clampOpacity(value: unknown, fallback: number): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) return fallback;
  return Math.min(100, Math.max(0, Math.round(value)));
}

export function normalizeChatBackgroundOpacity(value: unknown): number {
  return clampOpacity(value, DEFAULT_CHAT_BACKGROUND_OPACITY);
}

export function normalizeChatMessageOpacity(value: unknown): number {
  return clampOpacity(value, DEFAULT_CHAT_MESSAGE_OPACITY);
}

export interface ChatBackgroundDefaultsState {
  chatBackgroundOpacity?: number;
  chatBackgroundDefaultsVersion?: number;
}

/** Moves 0.1.119's untouched 25% image-opacity default to the 60% default, once per settings file. */
export function migrateChatBackgroundDefaults(settings: ChatBackgroundDefaultsState): void {
  if (settings.chatBackgroundDefaultsVersion === CHAT_BACKGROUND_DEFAULTS_VERSION) return;
  if (settings.chatBackgroundOpacity === LEGACY_CHAT_BACKGROUND_DEFAULT_OPACITY) {
    settings.chatBackgroundOpacity = DEFAULT_CHAT_BACKGROUND_OPACITY;
  }
  settings.chatBackgroundDefaultsVersion = CHAT_BACKGROUND_DEFAULTS_VERSION;
}

export function isChatBackgroundFile(value: unknown): value is string {
  return typeof value === 'string' && CHAT_BACKGROUND_FILE.test(value);
}

export function chatBackgroundUrl(image: unknown): string | null {
  return isChatBackgroundFile(image) ? `${CHAT_BACKGROUND_SCHEME}://chat/${image}` : null;
}

export function chatBackgroundImageValue(image: unknown): string {
  const url = chatBackgroundUrl(image);
  return url ? `url("${url}")` : 'none';
}

import { CHAT_BACKGROUND_SCHEME } from './protocolSchemes';

export const DEFAULT_CHAT_BACKGROUND_OPACITY = 25;
export const CHAT_BACKGROUND_EXTENSIONS = ['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'avif'] as const;
const CHAT_BACKGROUND_FILE = /^chat-background-\d+\.(png|jpe?g|gif|webp|bmp|avif)$/;

export function normalizeChatBackgroundOpacity(value: unknown): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) return DEFAULT_CHAT_BACKGROUND_OPACITY;
  return Math.min(100, Math.max(0, Math.round(value)));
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

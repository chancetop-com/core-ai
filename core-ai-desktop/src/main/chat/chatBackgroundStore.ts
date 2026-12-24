import { copyFileSync, existsSync, mkdirSync, statSync, unlinkSync } from 'node:fs';
import path from 'node:path';
import { CHAT_BACKGROUND_EXTENSIONS, isChatBackgroundFile } from '../../shared/chatBackground';

export const MAX_CHAT_BACKGROUND_BYTES = 30 * 1024 * 1024;

const CONTENT_TYPES: Record<string, string> = {
  png: 'image/png',
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
  gif: 'image/gif',
  webp: 'image/webp',
  bmp: 'image/bmp',
  avif: 'image/avif',
};

export interface StagedChatBackground {
  image: string;
  name: string;
}

export function stageChatBackground(sourcePath: string, dir: string): StagedChatBackground {
  const extension = path.extname(sourcePath).slice(1).toLowerCase();
  if (!(CHAT_BACKGROUND_EXTENSIONS as readonly string[]).includes(extension)) {
    throw new Error('Choose a PNG, JPEG, GIF, WebP, BMP or AVIF image');
  }
  const stat = statSync(sourcePath);
  if (!stat.isFile()) throw new Error('The selected path is not a file');
  if (stat.size === 0) throw new Error('The selected image is empty');
  if (stat.size > MAX_CHAT_BACKGROUND_BYTES) throw new Error('Image is too large (max 30 MB)');
  mkdirSync(dir, { recursive: true });
  let stamp = Date.now();
  let image = `chat-background-${stamp}.${extension}`;
  while (existsSync(path.join(dir, image))) {
    stamp += 1;
    image = `chat-background-${stamp}.${extension}`;
  }
  copyFileSync(sourcePath, path.join(dir, image));
  return { image, name: path.basename(sourcePath) };
}

export function removeChatBackground(image: unknown, dir: string): void {
  if (!isChatBackgroundFile(image)) return;
  try {
    unlinkSync(path.join(dir, image));
  } catch {
    /* already gone */
  }
}

export function chatBackgroundContentType(image: string): string {
  const extension = path.extname(image).slice(1).toLowerCase();
  return CONTENT_TYPES[extension] ?? 'application/octet-stream';
}

// Pure helpers for native image copy and save dialogs, kept Electron-free for unit tests.
import path from 'node:path';

export interface DecodedDataUrl {
  mime: string;
  ext: string;
  buffer: Buffer;
}

const MIME_TO_EXT: Record<string, string> = {
  'image/png': 'png',
  'image/jpeg': 'jpg',
  'image/jpg': 'jpg',
  'image/webp': 'webp',
  'image/gif': 'gif',
  'image/bmp': 'bmp',
  'image/svg+xml': 'svg',
  'image/x-icon': 'ico',
};

const DATA_URL_RE = /^data:(image\/[a-zA-Z0-9.+-]+);base64,([A-Za-z0-9+/=\r\n]+)$/;

export function decodeImageDataUrl(dataUrl: string): DecodedDataUrl | null {
  if (typeof dataUrl !== 'string') return null;
  const match = DATA_URL_RE.exec(dataUrl.trim());
  if (!match) return null;
  const mime = match[1].toLowerCase();
  const ext = MIME_TO_EXT[mime];
  if (!ext) return null;
  const base64 = match[2].replace(/\s+/g, '');
  if (!base64) return null;
  const buffer = Buffer.from(base64, 'base64');
  if (buffer.length === 0) return null;
  return { mime, ext, buffer };
}

/** Picks a safe single-segment file name for Save As dialogs (never escapes the downloads folder). */
export function defaultSaveName(options: { defaultName?: string; relativePath?: string; fallbackExt?: string }): string {
  const raw = (options.defaultName?.trim() || (options.relativePath ? path.basename(options.relativePath) : '')).trim();
  const cleaned = path.basename(raw.replace(/\\/g, '/')).replace(/[<>:"/\\|?*\u0000-\u001f]/g, '_').trim();
  if (cleaned && cleaned !== '.' && cleaned !== '..') {
    if (!path.extname(cleaned) && options.fallbackExt) return `${cleaned}.${options.fallbackExt}`;
    return cleaned;
  }
  return `image.${options.fallbackExt || 'png'}`;
}

export function saveDialogFiltersFor(fileName: string): Array<{ name: string; extensions: string[] }> {
  const ext = path.extname(fileName).replace(/^\./, '').toLowerCase();
  const filters: Array<{ name: string; extensions: string[] }> = [];
  if (ext) {
    filters.push({ name: `${ext.toUpperCase()} file`, extensions: [ext] });
  }
  filters.push({ name: 'All files', extensions: ['*'] });
  return filters;
}

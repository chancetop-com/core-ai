import { BrowserWindow, dialog, protocol } from 'electron';
import { createReadStream, statSync } from 'node:fs';
import path from 'node:path';
import { Readable } from 'node:stream';
import { CHAT_BACKGROUND_EXTENSIONS, isChatBackgroundFile } from '../../shared/chatBackground';
import { CHAT_BACKGROUND_SCHEME } from '../../shared/protocolSchemes';
import { chatBackgroundContentType } from './chatBackgroundStore';

export async function chooseChatBackgroundFile(parent: BrowserWindow | null): Promise<string | null> {
  const options = {
    title: 'Choose chat background image',
    properties: ['openFile' as const],
    filters: [{ name: 'Images', extensions: [...CHAT_BACKGROUND_EXTENSIONS] }],
  };
  const result = parent ? await dialog.showOpenDialog(parent, options) : await dialog.showOpenDialog(options);
  return result.canceled || !result.filePaths.length ? null : result.filePaths[0];
}

export function registerChatBackgroundProtocol(dir: string): void {
  protocol.handle(CHAT_BACKGROUND_SCHEME, async (request) => {
    if (request.method !== 'GET' && request.method !== 'HEAD') {
      return new Response('method not allowed', { status: 405 });
    }
    let url: URL;
    try {
      url = new URL(request.url);
    } catch {
      return new Response('bad request', { status: 400 });
    }
    if (url.hostname !== 'chat') return new Response('not found', { status: 404 });
    let name: string;
    try {
      name = decodeURIComponent(url.pathname.replace(/^\/+/, ''));
    } catch {
      return new Response('bad request', { status: 400 });
    }
    if (!isChatBackgroundFile(name)) return new Response('not found', { status: 404 });
    const target = path.join(dir, name);
    let size: number;
    try {
      const stat = statSync(target);
      if (!stat.isFile()) return new Response('not found', { status: 404 });
      size = stat.size;
    } catch {
      return new Response('not found', { status: 404 });
    }
    const headers = {
      'Content-Type': chatBackgroundContentType(name),
      'Content-Length': String(size),
      'Cache-Control': 'public, max-age=31536000, immutable',
    };
    if (request.method === 'HEAD' || size === 0) return new Response(null, { status: 200, headers });
    const stream = Readable.toWeb(createReadStream(target)) as unknown as ReadableStream;
    return new Response(stream, { status: 200, headers });
  });
}

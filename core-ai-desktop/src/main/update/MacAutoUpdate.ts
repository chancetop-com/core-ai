// Native macOS in-place update support via Electron's autoUpdater (Squirrel.Mac).
//
// Squirrel.Mac verifies Apple Developer ID code signatures before swapping the app bundle in place
// and relaunching without mounting a DMG or prompting Finder's "Replace" dialog. Because desktop
// releases live in a shared GitHub repo (`desktop-v*` tags), UpdateService downloads and SHA-512
// verifies the ZIP first, then feeds it to Squirrel.Mac over a single-use 127.0.0.1 HTTP server.
import { spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { createReadStream, statSync } from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import path from 'node:path';

export interface SquirrelUpdaterLike {
  setFeedURL(options: { url: string }): void;
  checkForUpdates(): void;
  quitAndInstall(): void;
  on(event: string, listener: (...args: unknown[]) => void): unknown;
  removeListener(event: string, listener: (...args: unknown[]) => void): unknown;
}

export interface LoopbackZipFeed {
  feedUrl: string;
  zipUrl: string;
  close(): Promise<void>;
}

/** Resolves the enclosing `.app` bundle from a macOS executable path (`.../App.app/Contents/MacOS/App`). */
export function resolveMacAppBundle(execPath: string): string | null {
  if (!execPath) return null;
  const bundle = path.resolve(execPath, '..', '..', '..');
  return bundle.endsWith('.app') ? bundle : null;
}

/** True when `codesign -dvv` output reports a Developer ID Application signature (not ad-hoc). */
export function hasDeveloperIdSignature(codesignOutput: string): boolean {
  return /^Authority=Developer ID Application:/m.test(codesignOutput)
    && !/^Signature=adhoc$/m.test(codesignOutput);
}

/** Checks whether the running packaged macOS app can safely use Squirrel.Mac in-place updates. */
export function isMacAppSignedForAutoUpdate(execPath: string = process.execPath, platform: NodeJS.Platform = process.platform): boolean {
  if (platform !== 'darwin') return false;
  const appBundle = resolveMacAppBundle(execPath);
  if (!appBundle) return false;
  try {
    const result = spawnSync('/usr/bin/codesign', ['-dvv', appBundle], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe'],
      timeout: 5_000,
    });
    if (result.error || result.status !== 0) return false;
    return hasDeveloperIdSignature(`${result.stdout ?? ''}\n${result.stderr ?? ''}`);
  } catch {
    return false;
  }
}

/** Serves a verified local ZIP over a one-shot 127.0.0.1 HTTP feed formatted for Squirrel.Mac. */
export async function startLoopbackZipFeed(zipPath: string, version: string): Promise<LoopbackZipFeed> {
  const size = statSync(zipPath).size;
  const token = randomBytes(16).toString('hex');
  const feedPath = `/${token}/feed.json`;
  const zipRoute = `/${token}/update.zip`;

  const server = http.createServer((req, res) => {
    if (req.method !== 'GET' && req.method !== 'HEAD') {
      res.writeHead(405).end();
      return;
    }
    const urlPath = (req.url ?? '').split('?')[0];
    if (urlPath === feedPath) {
      const addr = server.address() as AddressInfo | null;
      const body = JSON.stringify({
        url: `http://127.0.0.1:${addr?.port ?? 0}${zipRoute}`,
        name: version,
      });
      res.writeHead(200, {
        'content-type': 'application/json; charset=utf-8',
        'content-length': Buffer.byteLength(body),
        'cache-control': 'no-store',
      });
      res.end(req.method === 'HEAD' ? undefined : body);
      return;
    }
    if (urlPath === zipRoute) {
      res.writeHead(200, {
        'content-type': 'application/zip',
        'content-length': size,
        'cache-control': 'no-store',
      });
      if (req.method === 'HEAD') {
        res.end();
        return;
      }
      const stream = createReadStream(zipPath);
      stream.on('error', () => {
        if (!res.headersSent) res.writeHead(500);
        res.destroy();
      });
      stream.pipe(res);
      return;
    }
    res.writeHead(404).end();
  });

  await new Promise<void>((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', () => {
      server.removeListener('error', reject);
      resolve();
    });
  });

  const port = (server.address() as AddressInfo).port;
  return {
    feedUrl: `http://127.0.0.1:${port}${feedPath}`,
    zipUrl: `http://127.0.0.1:${port}${zipRoute}`,
    close: () => new Promise<void>((resolve) => {
      server.close(() => resolve());
    }),
  };
}

/**
 * Hands a locally verified ZIP to Squirrel.Mac, waits until Squirrel stages & verifies its
 * code signature, shuts down app workers cleanly, and triggers atomic replacement + relaunch.
 */
export async function stageAndQuitWithSquirrel(
  updater: SquirrelUpdaterLike,
  zipPath: string,
  version: string,
  beforeQuitAndInstall: () => Promise<void>,
  timeoutMs = 120_000,
): Promise<void> {
  const feed = await startLoopbackZipFeed(zipPath, version);
  try {
    await new Promise<void>((resolve, reject) => {
      let settled = false;
      const cleanup = (): void => {
        clearTimeout(timer);
        updater.removeListener('update-downloaded', onDownloaded);
        updater.removeListener('update-not-available', onNotAvailable);
        updater.removeListener('error', onError);
      };
      const done = (err?: Error): void => {
        if (settled) return;
        settled = true;
        cleanup();
        if (err) reject(err);
        else resolve();
      };
      const onDownloaded = (): void => done();
      const onNotAvailable = (): void => done(new Error('Squirrel rejected the staged macOS update'));
      const onError = (err: unknown): void => done(err instanceof Error ? err : new Error(String(err)));
      const timer = setTimeout(() => done(new Error('Timed out staging macOS update')), timeoutMs);

      updater.on('update-downloaded', onDownloaded);
      updater.on('update-not-available', onNotAvailable);
      updater.on('error', onError);

      try {
        updater.setFeedURL({ url: feed.feedUrl });
        updater.checkForUpdates();
      } catch (err) {
        done(err instanceof Error ? err : new Error(String(err)));
      }
    });
  } finally {
    await feed.close();
  }

  await beforeQuitAndInstall();
  updater.quitAndInstall();
}

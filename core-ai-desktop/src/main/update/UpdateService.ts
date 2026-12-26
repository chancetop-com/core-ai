// Update checks and one-click upgrade for the desktop app (design §4.7).
//
// Desktop releases share the core-ai GitHub repo with the CLI (`v*` tags) and the sandbox runtime
// (`sandbox-v*`), and the repo-wide "latest" release follows whichever stream published last —
// which is why electron-updater's GitHub provider cannot resolve a desktop update here. The check
// filters the release list down to the `desktop-v*` stream itself; the install step then speaks
// electron-updater's exact NSIS contract (`--updated /S --force-run`): silent install, forced
// relaunch of the new version.
//
// With auto-download on, a check that finds a newer release starts the download itself; the user
// is only asked whether to install now. Downloads are cached under a versioned name in the temp
// download directory, so a pending installer survives a restart while installers of any other
// release — including the one that just installed this version — are pruned.
import { createHash } from 'node:crypto';
import { createReadStream, createWriteStream, existsSync, mkdirSync, readdirSync, renameSync, rmSync, statSync } from 'node:fs';
import path from 'node:path';
import { Readable, Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { JSON_SCHEMA, load } from 'js-yaml';
import { compareVersions, releasesBetween, writtenNotes, type ReleaseNotes } from '../../shared/releaseNotes';

const RELEASES_API = 'https://api.github.com/repos/chancetop-com/core-ai/releases?per_page=100';
const DESKTOP_TAG_PATTERN = /^desktop-v(\d+(?:\.\d+)*)$/;
const PLATFORM_ASSET_KEY: Partial<Record<NodeJS.Platform, string>> = { win32: 'win', darwin: 'mac', linux: 'linux' };
const PLATFORM_FEED_ASSET: Partial<Record<NodeJS.Platform, string>> = { win32: 'latest.yml', darwin: 'latest-mac.yml' };

export type UpdatePhase = 'idle' | 'checking' | 'up-to-date' | 'available' | 'downloading' | 'downloaded' | 'installing' | 'ready' | 'error';

/** install = silent in-place install + relaunch (Windows NSIS or signed macOS Squirrel); download = open macOS dmg. */
export type UpdateInstallMode = 'install' | 'download' | 'manual';

export interface UpdateState {
  phase: UpdatePhase;
  currentVersion: string;
  latestVersion: string | null;
  releaseUrl: string | null;
  installMode: UpdateInstallMode;
  assetName: string | null;
  /** Bytes downloaded so far / expected, while phase = downloading. */
  transferred: number;
  total: number;
  error: string | null;
  devMode: boolean;
  /** What installing `latestVersion` brings: its notes and those of every skipped release, newest first. */
  releaseNotes: ReleaseNotes[];
}

export interface ReleaseAsset {
  name: string;
  url: string;
  size: number;
}

export interface DesktopRelease extends ReleaseNotes {
  url: string;
  assets: ReleaseAsset[];
}

function normalizeAssets(raw: unknown): ReleaseAsset[] {
  if (!Array.isArray(raw)) return [];
  const assets: ReleaseAsset[] = [];
  for (const entry of raw) {
    if (!entry || typeof entry !== 'object') continue;
    const item = entry as Record<string, unknown>;
    if (typeof item.name !== 'string' || typeof item.browser_download_url !== 'string') continue;
    assets.push({ name: item.name, url: item.browser_download_url, size: typeof item.size === 'number' ? item.size : 0 });
  }
  return assets;
}

/**
 * The `desktop-v*` releases of a GitHub releases payload. The prerelease flag is deliberately
 * ignored: desktop releases stay marked prerelease until signing/notarization ships.
 */
function desktopReleases(payload: unknown): DesktopRelease[] {
  if (!Array.isArray(payload)) return [];
  const releases: DesktopRelease[] = [];
  for (const entry of payload) {
    if (!entry || typeof entry !== 'object') continue;
    const release = entry as Record<string, unknown>;
    if (release.draft === true) continue;
    const match = typeof release.tag_name === 'string' ? DESKTOP_TAG_PATTERN.exec(release.tag_name) : null;
    if (!match) continue;
    releases.push({
      version: match[1],
      date: typeof release.published_at === 'string' ? release.published_at.slice(0, 10) : null,
      notes: writtenNotes(release.body),
      url: typeof release.html_url === 'string' ? release.html_url : '',
      assets: normalizeAssets(release.assets),
    });
  }
  return releases;
}

function newestRelease(releases: DesktopRelease[]): DesktopRelease | null {
  return releases.reduce<DesktopRelease | null>(
    (best, release) => (best && compareVersions(release.version, best.version) <= 0 ? best : release), null);
}

/** Picks the newest `desktop-v*` release from a GitHub releases payload. */
export function pickLatestDesktopRelease(payload: unknown): DesktopRelease | null {
  return newestRelease(desktopReleases(payload));
}

/** The notes between the running version and the newest one, without the rest of each release. */
function pendingNotes(releases: DesktopRelease[], current: string, latest: string): ReleaseNotes[] {
  return releasesBetween(releases, current, latest).map(({ version, date, notes }) => ({ version, date, notes }));
}

/** The installer for this platform, preferring the exact arch (e.g. core-ai-desktop-win-x64.exe). */
export function pickReleaseAsset(
  release: DesktopRelease,
  platform: NodeJS.Platform,
  arch: string,
  preferMacZip = false,
): ReleaseAsset | null {
  const key = PLATFORM_ASSET_KEY[platform];
  if (!key) return null;
  const prefix = `core-ai-desktop-${key}-`;
  if (platform === 'darwin') {
    const primary = preferMacZip ? `${prefix}${arch}.zip` : `${prefix}${arch}.dmg`;
    const fallback = preferMacZip ? `${prefix}${arch}.dmg` : `${prefix}${arch}.zip`;
    return release.assets.find((asset) => asset.name === primary)
      ?? release.assets.find((asset) => asset.name === fallback)
      ?? null;
  }
  return release.assets.find((asset) => asset.name.startsWith(`${prefix}${arch}.`))
    ?? release.assets.find((asset) => asset.name.startsWith(prefix))
    ?? null;
}

interface FeedFile {
  url?: string;
  sha512?: string;
  size?: number;
}

/** The top-level path can refer to a ZIP even when the selected installer is a DMG. */
export function parseLatestYml(text: string, assetName: string): { sha512: string; size: number } | null {
  let feed: (FeedFile & { files?: FeedFile[]; path?: string }) | null;
  try {
    feed = load(text, { schema: JSON_SCHEMA }) as typeof feed;
  } catch {
    return null;
  }
  if (!feed || !assetName) return null;
  let entry: FeedFile;
  if (feed.files === undefined) {
    if (feed.path !== assetName) return null;
    entry = feed;
  } else {
    if (!Array.isArray(feed.files)) return null;
    const matches = feed.files.filter((file) => file?.url === assetName);
    if (matches.length !== 1) return null;
    entry = matches[0];
  }
  const { sha512, size } = entry;
  if (typeof sha512 !== 'string' || !/^[A-Za-z0-9+/]{86}==$/.test(sha512)) return null;
  if (size !== undefined && (!Number.isSafeInteger(size) || size <= 0)) return null;
  return { sha512, size: size ?? 0 };
}

/**
 * The cached file name of an installer: the release asset name with the version inserted before
 * the extension (`core-ai-desktop-win-x64-0.1.3.exe`). The version has to be readable from the
 * name — it is what lets a later launch tell a still-pending installer from an already installed
 * one, and prune the rest of the temp directory.
 */
export function versionedDownloadName(assetName: string, version: string): string {
  const extension = path.extname(assetName);
  return `${assetName.slice(0, assetName.length - extension.length)}-${version}${extension}`;
}

/** The release version encoded in a cached installer name; null for partials and legacy files. */
export function versionFromDownloadName(name: string): string | null {
  const match = /-(\d+(?:\.\d+)+)\.[^.]+$/.exec(name);
  return match ? match[1] : null;
}

/** The exact arguments electron-updater passes to an NSIS update (NsisUpdater.doInstall). */
export function installArgs(): string[] {
  return ['--updated', '/S', '--force-run'];
}

export function installModeFor(
  platform: NodeJS.Platform,
  packaged: boolean,
  hasAsset: boolean,
  macInPlaceInstall = false,
): UpdateInstallMode {
  if (!packaged || !hasAsset) return 'manual';
  if (platform === 'win32') return 'install';
  if (platform === 'darwin') return macInPlaceInstall ? 'install' : 'download';
  return 'manual';
}

export interface UpdateServiceOptions {
  currentVersion: string;
  isPackaged: boolean;
  /** Where installer downloads are cached between attempts. */
  downloadDir: string;
  platform?: NodeJS.Platform;
  arch?: string;
  /** True when the running macOS app carries a Developer ID signature and can use Squirrel in-place updates. */
  macInPlaceInstall?: boolean;
  fetchImpl?: typeof fetch;
  onState?: (state: UpdateState) => void;
  /** Download a release as soon as a check finds it; installing still waits for the user. */
  autoDownload?: boolean;
  /** Windows NSIS or signed macOS Squirrel: install the verified artifact and relaunch. */
  install?: (installerPath: string, version: string) => Promise<void>;
  /** Unsigned/ad-hoc macOS fallback: open the downloaded dmg (mounts it; the user finishes the drag). */
  openFile?: (filePath: string) => Promise<void> | void;
}

function errorMessage(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

function httpMessage(status: number): string {
  if (status === 403) return 'GitHub rate limit reached (HTTP 403) — try again later';
  if (status === 404) return 'GitHub release asset not found (HTTP 404)';
  return `HTTP ${status}`;
}

async function fileSha512(file: string): Promise<string> {
  const hash = createHash('sha512');
  for await (const chunk of createReadStream(file)) hash.update(chunk as Buffer);
  return hash.digest('base64');
}

export class UpdateService {
  private readonly options: UpdateServiceOptions;
  private state: UpdateState;
  private autoDownload: boolean;
  private release: DesktopRelease | null = null;
  private checkInFlight: Promise<UpdateState> | null = null;
  private downloadInFlight: Promise<UpdateState> | null = null;
  private installInFlight: Promise<UpdateState> | null = null;
  private lastCheckAt = 0;
  private rateLimitedUntil = 0;
  private checkSilent = false;
  private downloaded: { version: string; path: string; sha512: string; size: number } | null = null;
  private lastProgressAt = 0;

  constructor(options: UpdateServiceOptions) {
    this.options = options;
    this.autoDownload = options.autoDownload === true;
    this.state = {
      phase: 'idle',
      currentVersion: options.currentVersion,
      latestVersion: null,
      releaseUrl: null,
      installMode: 'manual',
      assetName: null,
      transferred: 0,
      total: 0,
      error: null,
      devMode: !options.isPackaged,
      releaseNotes: [],
    };
  }

  snapshot(): UpdateState {
    return { ...this.state };
  }

  lastCheckTimestamp(): number {
    return this.lastCheckAt;
  }

  /** One in-flight check at a time: the About panel may ask again while a check is running. */
  check(options: { silent?: boolean } = {}): Promise<UpdateState> {
    const silent = Boolean(options.silent);
    if (silent && Date.now() < this.rateLimitedUntil) {
      return Promise.resolve(this.snapshot());
    }
    if (this.checkInFlight) {
      if (!silent && this.checkSilent) {
        this.checkSilent = false;
        const p = this.state.phase;
        if (p !== 'downloading' && p !== 'installing' && p !== 'ready') {
          this.setState({ phase: 'checking', error: null });
        }
      }
      return this.checkInFlight;
    }
    this.checkSilent = silent;
    this.checkInFlight = this.runCheck().finally(() => {
      this.checkInFlight = null;
      this.checkSilent = false;
    });
    return this.checkInFlight;
  }

  /** Fetches and verifies the installer, then stops at `downloaded` — installing is the user's call. */
  download(): Promise<UpdateState> {
    this.downloadInFlight ??= this.runDownload().finally(() => {
      this.downloadInFlight = null;
    });
    return this.downloadInFlight;
  }

  /**
   * Turns background downloading on or off. Enabling it while a release is already listed starts
   * that download immediately, so the Settings checkbox takes effect without another check.
   */
  setAutoDownload(enabled: boolean): void {
    this.autoDownload = enabled;
    if (enabled && this.state.phase === 'available' && this.state.installMode === 'install') void this.download();
  }

  /**
   * Deletes cached installers that can never be installed on this machine: every file whose name
   * does not carry `keepVersion`, which includes half-written `.part` files and downloads left by
   * older app versions. `null` empties the cache — the running version is the latest one.
   */
  cleanupDownloads(keepVersion: string | null = null): string[] {
    return this.removeDownloadFiles((name) => Boolean(keepVersion) && versionFromDownloadName(name) === keepVersion);
  }

  /** Removes leftovers that are not installers of any release (`*.part`, pre-versioning names). */
  cleanupAbandoned(): string[] {
    return this.removeDownloadFiles((name) => versionFromDownloadName(name) !== null);
  }

  private removeDownloadFiles(keep: (name: string) => boolean): string[] {
    const dir = this.options.downloadDir;
    let names: string[];
    try {
      names = readdirSync(dir);
    } catch {
      return [];
    }
    const removed: string[] = [];
    for (const name of names) {
      if (keep(name)) continue;
      const file = path.join(dir, name);
      try {
        if (!statSync(file).isFile()) continue;
        rmSync(file, { force: true });
        removed.push(file);
      } catch {
        // Another process holds the file; the next check or launch retries.
      }
    }
    try {
      if (readdirSync(dir).length === 0) rmSync(dir, { recursive: true, force: true });
    } catch {
      // A non-empty or in-use directory is left alone.
    }
    return removed;
  }

  /** Runs the already downloaded installer; the app hands over and exits. */
  install(): Promise<UpdateState> {
    this.installInFlight ??= this.runInstall().finally(() => {
      this.installInFlight = null;
    });
    return this.installInFlight;
  }

  private platform(): NodeJS.Platform {
    return this.options.platform ?? process.platform;
  }

  private arch(): string {
    return this.options.arch ?? process.arch;
  }

  private macInPlaceInstall(): boolean {
    return this.platform() === 'darwin' && this.options.macInPlaceInstall === true;
  }

  private setState(patch: Partial<UpdateState>): void {
    this.state = { ...this.state, ...patch };
    this.options.onState?.(this.snapshot());
  }

  private request(url: string): Promise<Response> {
    const impl = this.options.fetchImpl ?? fetch;
    return impl(url, {
      headers: { accept: 'application/vnd.github+json', 'user-agent': `core-ai-desktop/${this.options.currentVersion}` },
    });
  }

  private async fetchJson(url: string): Promise<unknown> {
    const response = await this.request(url);
    if (!response.ok) {
      if (response.status === 403 || response.status === 429) {
        this.applyRateLimitBackoff(response.headers?.get('retry-after') ?? null);
      }
      throw new Error(httpMessage(response.status));
    }
    return response.json();
  }

  private applyRateLimitBackoff(retryAfter: string | null): void {
    const defaultMs = 60 * 60 * 1000;
    let ms = defaultMs;
    if (retryAfter) {
      const secs = Number(retryAfter.trim());
      if (Number.isFinite(secs) && secs > 0) {
        ms = secs * 1000;
      } else {
        const at = Date.parse(retryAfter);
        if (Number.isFinite(at) && at > Date.now()) ms = at - Date.now();
      }
    }
    const clamped = Math.max(60 * 1000, Math.min(6 * 60 * 60 * 1000, ms));
    this.rateLimitedUntil = Math.max(this.rateLimitedUntil, Date.now() + clamped);
  }

  private async fetchText(url: string): Promise<string> {
    const response = await this.request(url);
    if (!response.ok) throw new Error(httpMessage(response.status));
    return response.text();
  }

  private async runCheck(): Promise<UpdateState> {
    this.lastCheckAt = Date.now();
    const wasDownloaded = this.state.phase === 'downloaded';
    const busyInitially = this.state.phase === 'downloading' || this.state.phase === 'installing' || this.state.phase === 'ready';
    if (!this.checkSilent && !busyInitially) this.setState({ phase: 'checking', error: null });
    try {
      const releases = desktopReleases(await this.fetchReleases());
      const release = newestRelease(releases);
      // Re-read live phase after the network await: user may have started downloading/installing
      // or reached `ready` while a silent check was in flight — never clobber or delete active files.
      if (this.state.phase === 'downloading' || this.state.phase === 'installing' || this.state.phase === 'ready') {
        return this.snapshot();
      }
      this.release = release;
      if (!release) {
        if (!this.checkSilent) this.setState({ phase: 'error', latestVersion: null, error: 'No desktop release found on GitHub' });
        return this.snapshot();
      }
      const asset = pickReleaseAsset(release, this.platform(), this.arch(), this.macInPlaceInstall());
      const hasUpdate = compareVersions(release.version, this.state.currentVersion) > 0;
      // A re-check must not hide an installer the user already downloaded: the update is still
      // pending, so keep the ready-to-install state for the same release.
      const isDownloaded = wasDownloaded || this.state.phase === 'downloaded';
      const keepDownloaded = hasUpdate && isDownloaded && this.downloaded?.version === release.version;
      if (!keepDownloaded) this.downloaded = null;
      const canMacInPlace = this.macInPlaceInstall() && Boolean(asset?.name.endsWith('.zip'));
      const nextPhase = !hasUpdate ? 'up-to-date' : keepDownloaded ? 'downloaded' : 'available';
      const nextPatch: Partial<UpdateState> = {
        phase: nextPhase,
        latestVersion: release.version,
        releaseUrl: release.url,
        assetName: asset?.name ?? null,
        installMode: installModeFor(this.platform(), this.options.isPackaged, Boolean(asset), canMacInPlace),
        releaseNotes: pendingNotes(releases, this.state.currentVersion, release.version),
        error: null,
      };
      const unchanged = this.checkSilent
        && this.state.phase === nextPatch.phase
        && this.state.latestVersion === nextPatch.latestVersion
        && this.state.assetName === nextPatch.assetName;
      if (!unchanged) this.setState(nextPatch);
      // Only the pending release's installer is worth keeping: a cached artifact of another
      // version can never be installed, and once this version is latest the cache is empty.
      this.cleanupDownloads(hasUpdate ? release.version : null);
      if (this.state.phase === 'available' && this.autoDownload && this.state.installMode === 'install') void this.download();
    } catch (error) {
      const msg = errorMessage(error);
      if (/\b(?:403|429)\b|rate limit/i.test(msg)) {
        this.applyRateLimitBackoff(null);
      }
      // A failed silent/re-check keeps the prior usable state, and never interrupts an active
      // download, install, or already-opened DMG (`ready`).
      const liveBusy = this.state.phase === 'downloading' || this.state.phase === 'installing' || this.state.phase === 'ready';
      if (!liveBusy && !this.checkSilent) {
        if (wasDownloaded) this.setState({ phase: 'downloaded', error: null });
        else this.setState({ phase: 'error', error: `Update check failed: ${msg}` });
      }
    }
    return this.snapshot();
  }

  /** One retry on transient network blips (TypeError: fetch failed); HTTP errors rethrow as-is. */
  private async fetchReleases(): Promise<unknown> {
    try {
      return await this.fetchJson(RELEASES_API);
    } catch (error) {
      if (!(error instanceof TypeError)) throw error;
      return this.fetchJson(RELEASES_API);
    }
  }

  private async runDownload(): Promise<UpdateState> {
    const release = this.release;
    const asset = release ? pickReleaseAsset(release, this.platform(), this.arch(), this.macInPlaceInstall()) : null;
    if ((this.state.phase !== 'available' && this.state.phase !== 'downloaded')
      || !release || !asset || this.state.installMode === 'manual') {
      return this.snapshot();
    }
    if (this.state.phase === 'downloaded' && this.downloaded?.version === release.version) return this.snapshot();
    try {
      this.setState({ phase: 'downloading', transferred: 0, total: asset.size, error: null });
      const target = path.join(this.options.downloadDir, versionedDownloadName(asset.name, release.version));
      const checksum = await this.downloadAndVerify(release, asset, target);
      if (this.state.installMode === 'install') {
        this.downloaded = {
          version: release.version,
          path: target,
          sha512: checksum.sha512,
          size: checksum.size,
        };
        this.setState({ phase: 'downloaded' });
      } else {
        await this.options.openFile?.(target);
        this.setState({ phase: 'ready' });
      }
    } catch (error) {
      this.setState({ phase: 'error', error: `Update failed: ${errorMessage(error)}` });
    }
    return this.snapshot();
  }

  private async runInstall(): Promise<UpdateState> {
    const downloaded = this.downloaded;
    if (this.state.phase !== 'downloaded' || !downloaded) return this.snapshot();
    try {
      // The installer waited on disk for the user's decision — re-check it before handing over.
      const intact = existsSync(downloaded.path)
        && statSync(downloaded.path).size === downloaded.size
        && await fileSha512(downloaded.path) === downloaded.sha512;
      if (!intact) {
        this.downloaded = null;
        this.setState({ phase: 'error', error: 'The downloaded installer changed on disk — download the update again' });
        return this.snapshot();
      }
      this.setState({ phase: 'installing' });
      await this.options.install?.(downloaded.path, downloaded.version);
    } catch (error) {
      this.setState({ phase: 'error', error: `Update failed: ${errorMessage(error)}` });
    }
    return this.snapshot();
  }

  private async downloadAndVerify(release: DesktopRelease, asset: ReleaseAsset, target: string): Promise<{ sha512: string; size: number }> {
    const feedName = PLATFORM_FEED_ASSET[this.platform()];
    const feed = release.assets.find((entry) => entry.name === feedName);
    if (!feed) throw new Error(`release ${release.version} has no ${feedName} checksum file`);
    const checksum = parseLatestYml(await this.fetchText(feed.url), asset.name);
    if (!checksum) throw new Error(`no valid checksum for ${asset.name} in ${feedName}`);
    if (checksum.size && asset.size && checksum.size !== asset.size) {
      throw new Error(`size mismatch for ${asset.name} in ${feedName}`);
    }
    const size = checksum.size || asset.size;

    if (existsSync(target) && statSync(target).size === size && await fileSha512(target) === checksum.sha512) {
      return { sha512: checksum.sha512, size };
    }
    await this.fetchAsset(asset, target);
    if ((size && statSync(target).size !== size) || await fileSha512(target) !== checksum.sha512) {
      rmSync(target, { force: true });
      throw new Error('checksum mismatch — the downloaded installer was discarded');
    }
    return { sha512: checksum.sha512, size };
  }

  private async fetchAsset(asset: ReleaseAsset, target: string): Promise<void> {
    const part = `${target}.part`;
    const response = await this.request(asset.url);
    if (!response.ok || !response.body) throw new Error(`installer download failed (${httpMessage(response.status)})`);
    const total = Number(response.headers.get('content-length')) || asset.size;
    let transferred = 0;
    const counter = new Transform({
      transform: (chunk: Buffer, _encoding, callback) => {
        transferred += chunk.length;
        this.reportProgress(transferred, total);
        callback(null, chunk);
      },
    });
    mkdirSync(path.dirname(target), { recursive: true });
    try {
      await pipeline(Readable.fromWeb(response.body as Parameters<typeof Readable.fromWeb>[0]), counter, createWriteStream(part));
    } catch (error) {
      rmSync(part, { force: true });
      throw error;
    }
    rmSync(target, { force: true });
    renameSync(part, target);
  }

  private reportProgress(transferred: number, total: number): void {
    const now = Date.now();
    if (now - this.lastProgressAt < 120 && transferred < total) return;
    this.lastProgressAt = now;
    this.setState({ transferred, total });
  }
}

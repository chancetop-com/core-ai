// Runtime probes and installers for the built-in skills. Skills are plain files; the external
// executables they drive are optional and owned by the user's machine. Installers run only after an
// explicit UI confirmation and stay on the official package channels.
import { execFile } from 'node:child_process';
import { statSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

export interface RuntimeStatus {
  present: boolean;
  version: string | null;
  path: string | null;
  detail: string;
  /** Latest version published on the tool's official channel, when it could be checked. */
  latest?: string | null;
  /** True only when both versions are known and the installed one is older. */
  updateAvailable?: boolean;
}

export interface InstallOutcome {
  ok: boolean;
  detail: string;
}

const SHORT_TIMEOUT = 20_000;
const DAEMON_TIMEOUT = 5_000;
const INSTALL_TIMEOUT = 10 * 60 * 1000;

export interface CommandResult {
  code: number;
  stdout: string;
  stderr: string;
}

function quoteShellArg(value: string): string {
  return /[\s"]/u.test(value) ? `"${value.replace(/"/g, '""')}"` : value;
}

export function launchSpec(file: string, args: string[]): { command: string; args: string[]; verbatim: boolean } {
  // CreateProcess cannot launch .cmd/.bat shims directly; npm and many global CLIs are exactly that.
  // cmd /s /c strips the first and last quote, so the whole command line is wrapped once more.
  if (process.platform !== 'win32' || !/\.(cmd|bat)$/i.test(file)) return { command: file, args, verbatim: false };
  return {
    command: process.env.ComSpec ?? 'cmd.exe',
    args: ['/d', '/s', '/c', `""${file}" ${args.map(quoteShellArg).join(' ')}"`],
    verbatim: true,
  };
}

function runCommand(file: string, args: string[], timeoutMs: number): Promise<CommandResult> {
  const spec = launchSpec(file, args);
  const extraDirs = path.isAbsolute(file) ? [path.dirname(file)] : [];
  return new Promise((resolve) => {
    execFile(spec.command, spec.args, {
      env: augmentedProcessEnv(extraDirs),
      timeout: timeoutMs,
      windowsHide: true,
      windowsVerbatimArguments: spec.verbatim,
      maxBuffer: 8 * 1024 * 1024,
    }, (error, stdout, stderr) => {
      const code = error === null ? 0 : typeof (error as { code?: unknown }).code === 'number' ? (error as { code: number }).code : 1;
      resolve({ code, stdout: String(stdout ?? ''), stderr: String(stderr ?? '') });
    });
  });
}

function lastLine(...texts: Array<string | undefined>): string {
  for (const text of texts) {
    const lines = (text ?? '').split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
    if (lines.length > 0) return lines[lines.length - 1];
  }
  return '';
}

function versionOf(output: string): string | null {
  const match = /(\d+\.\d+\.\d+[\w.+-]*)/.exec(output);
  return match ? match[1] : null;
}

function versionParts(value: string | null | undefined): [number, number, number] | null {
  if (!value) return null;
  const match = /(\d+)(?:\.(\d+))?(?:\.(\d+))?/.exec(value);
  if (!match) return null;
  return [Number(match[1]), Number(match[2] ?? 0), Number(match[3] ?? 0)];
}

export function compareVersions(left: string, right: string): number {
  const a = versionParts(left);
  const b = versionParts(right);
  if (!a || !b) return 0;
  for (let index = 0; index < 3; index += 1) {
    if (a[index] !== b[index]) return a[index] > b[index] ? 1 : -1;
  }
  return 0;
}

export function isNewerVersion(latest: string | null | undefined, current: string | null | undefined): boolean {
  if (!latest || !current) return false;
  return compareVersions(latest, current) > 0;
}

export function parsePypiVersion(json: unknown): string | null {
  const version = (json as { info?: { version?: unknown } } | null)?.info?.version;
  return typeof version === 'string' && version.trim() ? version.trim() : null;
}

export function parseNpmVersion(json: unknown): string | null {
  const version = (json as { version?: unknown } | null)?.version;
  return typeof version === 'string' && version.trim() ? version.trim() : null;
}

export function parseCuaManifestVersion(json: unknown): string | null {
  const version = (json as { versions?: { cli?: unknown } } | null)?.versions?.cli;
  return typeof version === 'string' && version.trim() ? version.trim() : null;
}

const LATEST_CACHE_TTL = 10 * 60 * 1000;
const LATEST_TIMEOUT = 4_000;
const latestCache = new Map<string, { at: number; value: string | null }>();

async function fetchJson(url: string): Promise<unknown> {
  const response = await fetch(url, {
    headers: { 'User-Agent': 'core-ai-desktop' },
    signal: AbortSignal.timeout(LATEST_TIMEOUT),
  });
  if (!response.ok) return null;
  return response.json().catch(() => null);
}

async function cachedLatest(key: string, load: () => Promise<string | null>): Promise<string | null> {
  const cached = latestCache.get(key);
  if (cached && Date.now() - cached.at < LATEST_CACHE_TTL) return cached.value;
  let value: string | null = null;
  try {
    value = await load();
  } catch {
    value = null;
  }
  latestCache.set(key, { at: Date.now(), value });
  return value;
}

/** Latest browser-use release on PyPI. */
export function latestBrowserUseVersion(): Promise<string | null> {
  return cachedLatest('browser-use', async () => parsePypiVersion(await fetchJson('https://pypi.org/pypi/browser-use/json')));
}

/** Latest openclaw-channel-gateway release on npm. */
export function latestOcgVersion(): Promise<string | null> {
  return cachedLatest('ocg', async () => parseNpmVersion(await fetchJson('https://registry.npmjs.org/openclaw-channel-gateway/latest')));
}

/** Latest CLI version in Cua's floating install manifest. */
export function latestCuaVersion(): Promise<string | null> {
  return cachedLatest('cua', async () => parseCuaManifestVersion(await fetchJson('https://github.com/trycua/cua/releases/download/cua-install-latest/release-artifacts.json')));
}

function executableExtensions(): string[] {
  if (process.platform !== 'win32') return [''];
  const raw = process.env.PATHEXT ?? '.COM;.EXE;.BAT;.CMD';
  return raw.split(';').map((extension) => extension.trim().toLowerCase()).filter(Boolean);
}

function candidateNames(name: string): string[] {
  if (process.platform !== 'win32') return [name];
  const extensions = executableExtensions();
  const preferred = ['.exe', '.com', '.cmd', '.bat'];
  const rest = extensions.filter((extension) => !preferred.includes(extension));
  // Never prefer the extensionless sh shim npm writes next to its .cmd wrapper.
  return [...preferred, ...rest].map((extension) => `${name}${extension}`);
}

/** PATH plus the install locations uv/pipx/npm/Homebrew use that packaged GUI apps do not inherit. */
export function runtimeSearchDirs(extraDirs: string[] = []): string[] {
  const home = os.homedir();
  const dirs = (process.env.PATH ?? '').split(path.delimiter).filter(Boolean);
  const extra = process.platform === 'win32'
    ? [
        ...extraDirs,
        path.join(home, '.local', 'bin'),
        path.join(process.env.APPDATA ?? path.join(home, 'AppData', 'Roaming'), 'npm'),
        path.join(process.env.LOCALAPPDATA ?? path.join(home, 'AppData', 'Local'), 'Programs', 'cua', 'bin'),
      ]
    : [
        ...extraDirs,
        path.join(home, '.local', 'bin'),
        path.join(home, '.core-ai', 'bin'),
        '/opt/homebrew/bin',
        '/opt/homebrew/sbin',
        '/usr/local/bin',
      ];
  for (const dir of extra) if (dir && !dirs.includes(dir)) dirs.push(dir);
  return dirs;
}

export function augmentedProcessEnv(extraDirs: string[] = []): NodeJS.ProcessEnv {
  return { ...process.env, PATH: runtimeSearchDirs(extraDirs).join(path.delimiter) };
}

function searchDirs(): string[] {
  return runtimeSearchDirs();
}

function isFile(file: string): boolean {
  try {
    return statSync(file).isFile();
  } catch {
    return false;
  }
}

export function resolveExecutable(name: string): string | null {
  if (path.isAbsolute(name)) return isFile(name) ? name : null;
  for (const dir of searchDirs()) {
    for (const candidate of candidateNames(name)) {
      const file = path.join(dir, candidate);
      if (isFile(file)) return file;
    }
  }
  return null;
}

export async function probeCommand(name: string, args: string[] = ['--version']): Promise<RuntimeStatus> {
  const file = resolveExecutable(name);
  if (!file) return { present: false, version: null, path: null, detail: `${name} is not installed` };
  const result = await runCommand(file, args, SHORT_TIMEOUT);
  if (result.code !== 0) {
    return { present: true, version: null, path: file, detail: lastLine(result.stderr, result.stdout) || `exited with ${result.code}` };
  }
  return { present: true, version: versionOf(result.stdout), path: file, detail: file };
}

export async function browserUseStatus(): Promise<RuntimeStatus> {
  const [status, latest] = await Promise.all([probeCommand('browser-use'), latestBrowserUseVersion()]);
  return {
    ...status,
    latest,
    updateAvailable: status.present && isNewerVersion(latest, status.version),
  };
}

export async function ocgStatus(): Promise<RuntimeStatus & { daemon: string | null }> {
  const [status, latest] = await Promise.all([probeCommand('ocg'), latestOcgVersion()]);
  const enriched = {
    ...status,
    latest,
    updateAvailable: status.present && isNewerVersion(latest, status.version),
  };
  if (!status.present || !status.path) return { ...enriched, daemon: null };
  const result = await runCommand(status.path, ['daemon', 'status', '--json'], DAEMON_TIMEOUT);
  let daemon: string | null = null;
  try {
    const data = JSON.parse(result.stdout.trim()) as { running?: unknown; reachable?: unknown; status?: unknown };
    if (typeof data.running === 'boolean') daemon = data.running ? 'running' : 'stopped';
    else if (typeof data.reachable === 'boolean') daemon = data.reachable ? 'running' : 'stopped';
    else if (typeof data.status === 'string') daemon = data.status;
  } catch {
    // older OCG versions do not support --json; the version probe is enough for the panel
  }
  return { ...enriched, daemon };
}

/** Installs browser-use through uv/pipx/pip, whichever the machine already has. */
export async function installBrowserUse(): Promise<InstallOutcome> {
  const uv = resolveExecutable('uv');
  if (uv) {
    const result = await runCommand(uv, ['tool', 'install', '--python', '3.12', '--upgrade', '--force', 'browser-use'], INSTALL_TIMEOUT);
    const detail = lastLine(result.stdout, result.stderr) || `uv exited with ${result.code}`;
    return { ok: result.code === 0, detail };
  }
  const pipx = resolveExecutable('pipx');
  if (pipx) {
    const result = await runCommand(pipx, ['install', '--force', 'browser-use'], INSTALL_TIMEOUT);
    return { ok: result.code === 0, detail: lastLine(result.stdout, result.stderr) || `pipx exited with ${result.code}` };
  }
  const python = resolveExecutable('python') ?? resolveExecutable('python3');
  if (python) {
    const result = await runCommand(python, ['-m', 'pip', 'install', '--user', '--upgrade', 'browser-use'], INSTALL_TIMEOUT);
    return { ok: result.code === 0, detail: lastLine(result.stdout, result.stderr) || `pip exited with ${result.code}` };
  }
  return {
    ok: false,
    detail: 'uv/pipx/python not found. Install uv first, then run: uv tool install --python 3.12 browser-use',
  };
}

/** Runs the OCG CLI with the same .cmd handling as the other runtime probes. */
export function runOcg(args: string[], timeoutMs = 30_000): Promise<CommandResult> {
  const file = resolveExecutable('ocg');
  if (!file) return Promise.resolve({ code: 127, stdout: '', stderr: 'ocg is not installed' });
  return runCommand(file, args, timeoutMs);
}

/** Installs the OCG CLI globally with npm (Node >= 22.12 is a package requirement). */
export async function installOcg(): Promise<InstallOutcome> {
  const npm = resolveExecutable('npm');
  if (!npm) return { ok: false, detail: 'npm not found. Install Node.js 22.12+ first.' };
  const result = await runCommand(npm, ['install', '-g', 'openclaw-channel-gateway'], INSTALL_TIMEOUT);
  return { ok: result.code === 0, detail: lastLine(result.stdout, result.stderr) || `npm exited with ${result.code}` };
}

/** The engine runs `core-ai-cli ...` from the agent's shell; put the bundled binary first. */
export function withExecutableOnPath(env: Record<string, string>, directory: string): Record<string, string> {
  const pathKey = Object.keys(process.env).find((key) => key.toUpperCase() === 'PATH') ?? 'PATH';
  const separator = process.platform === 'win32' ? ';' : ':';
  const current = env[pathKey] ?? process.env[pathKey] ?? '';
  // Moving an existing entry to the front matters: npm puts node_modules/.bin first, so merely
  // checking `includes` would leave a globally installed core-ai-cli ahead of the bundled one.
  const parts = current.split(separator).filter((part) => Boolean(part) && part !== directory);
  parts.unshift(directory);
  return { ...env, [pathKey]: parts.join(separator) };
}

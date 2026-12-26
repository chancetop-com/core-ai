// The shells behind the Terminal panel. They belong to the person at the keyboard, not to the agent:
// a login shell in the opened folder with the user's own environment.
import { existsSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import type { TerminalData, TerminalExit, TerminalStartRequest, TerminalStartResult } from '../../shared/terminal';
import { resolveExecutable } from '../plugins/pluginTerminal';

export interface Pty {
  onData(listener: (data: string) => void): unknown;
  onExit(listener: (event: { exitCode: number }) => void): unknown;
  write(data: string): void;
  resize(cols: number, rows: number): void;
  pause(): void;
  resume(): void;
  kill(): void;
}

export type SpawnPty = (file: string, args: string[], options: { name: string; cols: number; rows: number; cwd: string; env: Record<string, string> }) => Pty;

export interface TerminalSink {
  data(event: TerminalData): void;
  exit(event: TerminalExit): void;
}

const MAX_TERMINALS = 24;
/** A command that prints faster than the panel can draw is held back instead of filling memory. */
const PAUSE_ABOVE = 512 * 1024;
const RESUME_BELOW = 64 * 1024;

interface Running {
  pty: Pty;
  pending: number;
  paused: boolean;
}

export class TerminalService {
  private readonly running = new Map<string, Running>();

  constructor(private readonly sink: TerminalSink, private readonly spawn: SpawnPty = spawnNative) {}

  start(request: TerminalStartRequest): TerminalStartResult {
    if (this.running.has(request.id)) return { ok: false, error: 'This terminal is already running.' };
    if (this.running.size >= MAX_TERMINALS) return { ok: false, error: `Close a terminal first: ${MAX_TERMINALS} are already open.` };
    if (!existsSync(request.workspace)) return { ok: false, error: `The folder no longer exists: ${request.workspace}` };
    const { file, args } = userShell(request.workspace);
    let pty: Pty;
    try {
      pty = this.spawn(file, args, {
        name: 'xterm-256color', cols: clamp(request.cols, 2, 1000), rows: clamp(request.rows, 1, 1000), cwd: request.workspace, env: terminalEnv(process.env),
      });
    } catch (error) {
      return { ok: false, error: `Could not start ${file}: ${error instanceof Error ? error.message : String(error)}` };
    }
    const terminal: Running = { pty, pending: 0, paused: false };
    this.running.set(request.id, terminal);
    pty.onData((data) => {
      if (this.running.get(request.id) !== terminal) return;
      terminal.pending += data.length;
      if (!terminal.paused && terminal.pending > PAUSE_ABOVE) {
        terminal.paused = true;
        pty.pause();
      }
      this.sink.data({ id: request.id, data });
    });
    pty.onExit(({ exitCode }) => {
      if (this.running.get(request.id) !== terminal) return;
      this.running.delete(request.id);
      this.sink.exit({ id: request.id, exitCode });
    });
    return { ok: true, shell: path.basename(file) };
  }

  write(id: string, data: string): void {
    this.running.get(id)?.pty.write(data);
  }

  resize(id: string, cols: number, rows: number): void {
    try {
      this.running.get(id)?.pty.resize(clamp(cols, 2, 1000), clamp(rows, 1, 1000));
    } catch {
      // The shell ended between the layout change and this call.
    }
  }

  /** The panel has drawn this many characters. */
  acknowledge(id: string, length: number): void {
    const terminal = this.running.get(id);
    if (!terminal) return;
    terminal.pending = Math.max(0, terminal.pending - length);
    if (terminal.paused && terminal.pending < RESUME_BELOW) {
      terminal.paused = false;
      terminal.pty.resume();
    }
  }

  kill(id: string): void {
    const terminal = this.running.get(id);
    if (!terminal) return;
    this.running.delete(id);
    try {
      terminal.pty.kill();
    } catch {
      // Already gone.
    }
  }

  killAll(): void {
    for (const id of [...this.running.keys()]) this.kill(id);
  }
}

function spawnNative(file: string, args: string[], options: Parameters<SpawnPty>[2]): Pty {
  // Loaded on first use: a missing native binary must only cost the terminal, not the app. On Windows
  // it also starts a worker thread from its own folder, which has to be a real one outside the archive.
  const packed = path.resolve(__dirname, '..', 'node_modules', 'node-pty');
  const unpacked = packed.replace(/app\.asar(?=[\\/])/, 'app.asar.unpacked');
  const native = (process.platform === 'win32' && unpacked !== packed ? require(unpacked) : require('node-pty')) as { spawn: SpawnPty };
  return native.spawn(file, args, options);
}

export function userShell(workspace: string, platform = process.platform, env = process.env): { file: string; args: string[] } {
  if (platform === 'win32') {
    const file = resolveExecutable('pwsh', workspace) ?? resolveExecutable('powershell', workspace) ?? env.ComSpec ?? 'cmd.exe';
    return { file, args: /(?:pwsh|powershell)\.exe$/i.test(file) ? ['-NoLogo'] : [] };
  }
  const account = (() => {
    try {
      return os.userInfo().shell;
    } catch {
      return null;
    }
  })();
  const file = [env.SHELL, account, '/bin/zsh', '/bin/bash'].find((shell) => shell && path.isAbsolute(shell) && existsSync(shell)) ?? '/bin/sh';
  return { file, args: ['-l'] };
}

export function terminalEnv(source: NodeJS.ProcessEnv, platform = process.platform): Record<string, string> {
  const env: Record<string, string> = {};
  for (const [key, value] of Object.entries(source)) {
    // Electron's switches would change how Electron-based tools started from this shell behave.
    if (value !== undefined && !/^(ELECTRON_|CORE_AI_|COREAI_)/i.test(key)) env[key] = value;
  }
  env.TERM_PROGRAM = 'core-ai-desktop';
  env.COLORTERM = 'truecolor';
  // Apps opened from Finder get no locale, and the shell then prints non-ASCII file names as escapes.
  if (platform !== 'win32' && !env.LC_ALL && !env.LC_CTYPE && !env.LANG) env.LANG = 'en_US.UTF-8';
  return env;
}

function clamp(value: number, min: number, max: number): number {
  return Number.isFinite(value) ? Math.min(max, Math.max(min, Math.floor(value))) : min;
}

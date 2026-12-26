// Reads the uncommitted changes of the opened folder through the git command line. Nothing here
// writes: no index refresh, no hooks, no external diff or text conversion programs.
import { execFile } from 'node:child_process';
import { existsSync } from 'node:fs';
import { readFile, stat } from 'node:fs/promises';
import path from 'node:path';
import type { GitChangedFile, GitChanges, GitFileDiff, GitFileStatus } from '../../shared/gitChanges';
import { resolveInsideWorkspace } from '../artifacts/artifactPath';
import { resolveExecutable, sanitizedEnv } from '../plugins/pluginTerminal';

const TIMEOUT_MS = 20_000;
const MAX_LIST_BYTES = 16 * 1024 * 1024;
const MAX_PATCH_BYTES = 1024 * 1024;
const MAX_FILES = 500;
/** New files have no diff to count, so their lines are read; larger ones are listed without a count. */
const MAX_COUNTED_BYTES = 512 * 1024;

const SAFE_CONFIG = ['--literal-pathspecs', '-c', 'core.quotepath=false', '-c', 'core.fsmonitor=false', '-c', `core.hooksPath=${process.platform === 'win32' ? 'NUL' : '/dev/null'}`];
const SAFE_DIFF = ['--no-color', '--no-ext-diff', '--no-textconv', '--ignore-submodules=dirty', '--relative', '-M'];

interface GitOutput {
  code: number;
  stdout: string;
  stderr: string;
  overflow: boolean;
}

export class GitChangesReader {
  constructor(private readonly findGit: (workspace: string) => string | null = (workspace) => resolveExecutable('git', workspace)) {}

  async list(workspace: string): Promise<GitChanges> {
    if (!isInRepository(workspace)) return { available: false, reason: 'not-a-repository' };
    const git = this.findGit(workspace);
    if (!git) return { available: false, reason: 'git-missing' };
    const [branch, diff, unmerged, untracked] = await Promise.all([
      this.branch(git, workspace),
      this.diffFromCommit(git, workspace, ['--raw', '--numstat', '-z', '--', '.'], MAX_LIST_BYTES),
      run(git, ['ls-files', '--unmerged', '-z', '--', '.'], workspace, MAX_LIST_BYTES),
      run(git, ['ls-files', '--others', '--exclude-standard', '-z', '--', '.'], workspace, MAX_LIST_BYTES),
    ]);
    const failed = [diff, unmerged, untracked].find((output) => output.code !== 0);
    if (failed) return { available: false, reason: 'failed', detail: failed.stderr.trim().split('\n')[0] || `git exited with code ${failed.code}` };

    // Compared with a commit, a conflicted file looks like any modified one.
    const conflicted = new Set(unmerged.stdout.split('\0').map((entry) => entry.slice(entry.indexOf('\t') + 1)));
    const files = parseChanges(diff.stdout).map((file): GitChangedFile => (conflicted.has(file.path) ? { ...file, status: 'conflicted' } : file));
    // A nested repository is listed as a folder; its files belong to that repository.
    const added = untracked.stdout.split('\0').filter((file) => file && !file.endsWith('/'));
    const room = Math.max(0, MAX_FILES - files.length);
    const listed = await Promise.all(added.slice(0, room).map(async (file): Promise<GitChangedFile> => ({
      path: file, oldPath: null, status: 'untracked', additions: await countLines(workspace, file), deletions: 0,
    })));
    const all = [...files.slice(0, MAX_FILES), ...listed].sort((left, right) => (left.path < right.path ? -1 : 1));
    return { available: true, branch, files: all, truncated: files.length + added.length > MAX_FILES };
  }

  async diff(workspace: string, file: Pick<GitChangedFile, 'path' | 'oldPath' | 'status'>): Promise<GitFileDiff> {
    if (file.status === 'untracked') return newFilePatch(workspace, file.path);
    const git = this.findGit(workspace);
    if (!git) return { kind: 'unavailable', detail: 'git was not found' };
    const paths = file.oldPath ? [file.oldPath, file.path] : [file.path];
    const output = await this.diffFromCommit(git, workspace, ['--', ...paths], MAX_PATCH_BYTES);
    if (output.overflow) return { kind: 'too-large' };
    if (output.code !== 0) return { kind: 'unavailable', detail: output.stderr.trim().split('\n')[0] || 'git diff failed' };
    if (/^Binary files .* differ$/m.test(output.stdout) && !output.stdout.includes('\n@@ ')) return { kind: 'binary' };
    return { kind: 'patch', patch: output.stdout };
  }

  /** Files git knows or would add, for searching by name; null when the folder is not in a repository. */
  async files(workspace: string): Promise<string[] | null> {
    const git = isInRepository(workspace) ? this.findGit(workspace) : null;
    if (!git) return null;
    const output = await run(git, ['ls-files', '--cached', '--others', '--exclude-standard', '-z', '--', '.'], workspace, MAX_LIST_BYTES);
    if (output.code !== 0) return null;
    return [...new Set(output.stdout.split('\0').filter((file) => file && !file.endsWith('/')))];
  }

  /** Against the last commit, or against an empty tree in a repository that has none yet. */
  private async diffFromCommit(git: string, workspace: string, args: string[], limit: number): Promise<GitOutput> {
    const output = await run(git, ['diff', 'HEAD', ...SAFE_DIFF, ...args], workspace, limit);
    if (output.code === 0 || output.overflow) return output;
    const head = await run(git, ['rev-parse', '--verify', '--quiet', 'HEAD^{commit}'], workspace, 4096);
    if (head.code === 0) return output;
    const empty = await run(git, ['hash-object', '-t', 'tree', '--stdin'], workspace, 4096);
    return empty.code === 0 ? run(git, ['diff', empty.stdout.trim(), ...SAFE_DIFF, ...args], workspace, limit) : output;
  }

  private async branch(git: string, workspace: string): Promise<string | null> {
    const named = await run(git, ['symbolic-ref', '--quiet', '--short', 'HEAD'], workspace, 4096);
    if (named.code === 0) return named.stdout.trim() || null;
    const detached = await run(git, ['rev-parse', '--short', 'HEAD'], workspace, 4096);
    return detached.code === 0 ? detached.stdout.trim() : null;
  }
}

/** Looking for `.git` first keeps plain folders from running git, which on a bare Mac asks to install Xcode tools. */
export function isInRepository(workspace: string): boolean {
  let dir = path.resolve(workspace);
  for (;;) {
    if (existsSync(path.join(dir, '.git'))) return true;
    const parent = path.dirname(dir);
    if (parent === dir) return false;
    dir = parent;
  }
}

const STATUS: Record<string, GitFileStatus> = { A: 'added', C: 'added', D: 'deleted', R: 'renamed' };

/** Reads `git diff --raw --numstat -z`: the changed files first, then their line counts. */
export function parseChanges(output: string): GitChangedFile[] {
  const files = new Map<string, GitChangedFile>();
  const tokens = output.split('\0');
  for (let index = 0; index < tokens.length; index += 1) {
    const raw = /^:\d+ \d+ \S+ \S+ ([A-Z])\d*$/.exec(tokens[index]);
    if (raw) {
      const from = tokens[index += 1];
      const file = raw[1] === 'R' || raw[1] === 'C' ? tokens[index += 1] : from;
      files.set(file, { path: file, oldPath: raw[1] === 'R' ? from : null, status: STATUS[raw[1]] ?? 'modified', additions: null, deletions: null });
      continue;
    }
    const counts = /^(\d+|-)\t(\d+|-)\t([\s\S]*)$/.exec(tokens[index]);
    if (!counts) continue;
    // A rename leaves the path empty and puts the old and the new one in the next two fields.
    const file = files.get(counts[3] || tokens[index += 2]);
    if (!file || counts[1] === '-') continue;
    file.additions = Number(counts[1]);
    file.deletions = Number(counts[2]);
  }
  return [...files.values()];
}

async function countLines(workspace: string, file: string): Promise<number | null> {
  const content = await readNewFile(workspace, file, MAX_COUNTED_BYTES).catch(() => null);
  if (!content || content.includes(0)) return null;
  return splitLines(content.toString('utf8')).lines.length;
}

async function newFilePatch(workspace: string, file: string): Promise<GitFileDiff> {
  let content: Buffer | null;
  try {
    content = await readNewFile(workspace, file, MAX_PATCH_BYTES);
  } catch {
    return { kind: 'unavailable', detail: 'The file is no longer there.' };
  }
  if (!content) return { kind: 'too-large' };
  if (content.includes(0)) return { kind: 'binary' };
  const { lines, terminated } = splitLines(content.toString('utf8'));
  if (!lines.length) return { kind: 'patch', patch: '' };
  const body = lines.map((line) => `+${line}`).join('\n');
  return { kind: 'patch', patch: `@@ -0,0 +1,${lines.length} @@\n${body}\n${terminated ? '' : '\\ No newline at end of file\n'}` };
}

/** Null when the file is larger than the limit. */
async function readNewFile(workspace: string, file: string, limit: number): Promise<Buffer | null> {
  const target = resolveInsideWorkspace(workspace, file);
  if (!target) throw new Error('outside the opened folder');
  const info = await stat(target);
  if (!info.isFile()) throw new Error('not a file');
  return info.size > limit ? null : readFile(target);
}

function splitLines(text: string): { lines: string[]; terminated: boolean } {
  if (!text) return { lines: [], terminated: true };
  const terminated = text.endsWith('\n');
  return { lines: (terminated ? text.slice(0, -1) : text).split('\n'), terminated };
}

function run(git: string, args: string[], cwd: string, maxBuffer: number): Promise<GitOutput> {
  return new Promise((resolve) => {
    const child = execFile(git, [...SAFE_CONFIG, ...args], {
      cwd,
      maxBuffer,
      timeout: TIMEOUT_MS,
      windowsHide: true,
      // The agent may be committing at the same moment: never take the index lock from it.
      env: { ...sanitizedEnv(process.env), GIT_OPTIONAL_LOCKS: '0', GIT_TERMINAL_PROMPT: '0', LC_ALL: 'C' },
    }, (error, stdout, stderr) => {
      const code = error ? (typeof error.code === 'number' ? error.code : 1) : 0;
      const overflow = (error as NodeJS.ErrnoException | null)?.code === 'ERR_CHILD_PROCESS_STDIO_MAXBUFFER';
      resolve({ code, stdout, stderr: stderr || (error && typeof error.code !== 'number' ? error.message : ''), overflow });
    });
    child.stdin?.end();
  });
}

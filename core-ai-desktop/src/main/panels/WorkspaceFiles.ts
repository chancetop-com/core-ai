// Lists, reads and finds files of the opened folder for the Files panel. Read-only, and every path is
// resolved through symlinks first: nothing outside the folder is ever opened.
import { realpathSync } from 'node:fs';
import { open, readdir, readFile, stat } from 'node:fs/promises';
import path from 'node:path';
import { rankPaths, type DirectoryListing, type FileEntry, type FilePreview, type FileSearchResult } from '../../shared/workspaceFiles';
import { isInside } from '../artifacts/artifactPath';

const MAX_ENTRIES = 2_000;
const MAX_TEXT_BYTES = 1024 * 1024;
const MAX_IMAGE_BYTES = 12 * 1024 * 1024;
const MAX_INDEXED = 50_000;
const MAX_RESULTS = 200;
const INDEX_TTL_MS = 15_000;
const SNIFF_BYTES = 8_192;

const IMAGE_TYPES: Record<string, string> = {
  '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.gif': 'image/gif', '.webp': 'image/webp',
  '.bmp': 'image/bmp', '.ico': 'image/x-icon',
};
/** Only used outside git repositories, where nothing says which folders are generated. */
const GENERATED_DIRS = new Set(['node_modules', '.gradle', '.venv', 'venv', '__pycache__', '.next', '.cache', '.turbo', 'build', 'dist', 'out', 'target']);

interface Index {
  paths: string[];
  complete: boolean;
  builtAt: number;
}

export class WorkspaceFiles {
  private readonly indexes = new Map<string, Promise<Index>>();

  constructor(private readonly repositoryFiles: (workspace: string) => Promise<string[] | null>) {}

  async list(workspace: string, directory: string): Promise<DirectoryListing> {
    const root = realpath(workspace);
    const target = root && resolveInside(root, directory);
    if (!root || !target) return { ok: false, error: 'This folder is not inside the opened folder.' };
    try {
      const found = (await readdir(target, { withFileTypes: true })).filter((entry) => entry.name !== '.git');
      const entries = await Promise.all(found.slice(0, MAX_ENTRIES).map(async (entry): Promise<FileEntry | null> => {
        const relative = directory ? `${directory}/${entry.name}` : entry.name;
        if (entry.isDirectory()) return { name: entry.name, path: relative, kind: 'dir', outside: false };
        if (entry.isFile()) return { name: entry.name, path: relative, kind: 'file', outside: false };
        if (!entry.isSymbolicLink()) return null;
        const linked = realpath(path.join(target, entry.name));
        const info = linked ? await stat(linked).catch(() => null) : null;
        // A link back to one of its own parents would unfold forever.
        const outside = !linked || !info || !(linked === root || isInside(root, linked)) || isInside(linked, path.join(target, entry.name));
        return { name: entry.name, path: relative, kind: info?.isDirectory() ? 'dir' : 'file', outside };
      }));
      return { ok: true, entries: entries.filter((entry): entry is FileEntry => entry !== null).sort(byKindAndName), truncated: found.length > MAX_ENTRIES };
    } catch (error) {
      return { ok: false, error: readError(error) };
    }
  }

  async read(workspace: string, file: string): Promise<FilePreview> {
    const root = realpath(workspace);
    const target = root && file ? resolveInside(root, file) : null;
    if (!target) return { kind: 'missing', detail: 'The file is no longer there, or it is outside the opened folder.' };
    try {
      const info = await stat(target);
      if (!info.isFile()) return { kind: 'missing', detail: 'This is not a regular file.' };
      const meta = { size: info.size, version: `${info.size}-${info.mtimeMs}` };
      const type = IMAGE_TYPES[path.extname(target).toLowerCase()];
      if (type) {
        if (info.size > MAX_IMAGE_BYTES) return { kind: 'too-large', ...meta };
        return { kind: 'image', dataUrl: `data:${type};base64,${(await readFile(target)).toString('base64')}`, ...meta };
      }
      const content = await readHead(target, MAX_TEXT_BYTES);
      if (content.subarray(0, SNIFF_BYTES).includes(0)) return { kind: 'binary', ...meta };
      return { kind: 'text', text: new TextDecoder().decode(content), truncated: info.size > content.length, ...meta };
    } catch (error) {
      return { kind: 'missing', detail: readError(error) };
    }
  }

  async search(workspace: string, query: string): Promise<FileSearchResult> {
    if (!query.trim()) return { paths: [], truncated: false };
    const index = await this.index(workspace);
    const result = rankPaths(index.paths, query, MAX_RESULTS);
    return { paths: result.paths, truncated: result.truncated || !index.complete };
  }

  private async index(workspace: string): Promise<Index> {
    const cached = await this.indexes.get(workspace);
    if (cached && Date.now() - cached.builtAt < INDEX_TTL_MS) return cached;
    const building = this.build(workspace);
    // One folder is searched at a time; the index of a folder that was left is not worth keeping.
    this.indexes.clear();
    this.indexes.set(workspace, building);
    return building;
  }

  private async build(workspace: string): Promise<Index> {
    const known = await this.repositoryFiles(workspace).catch(() => null);
    if (known) return { paths: known.slice(0, MAX_INDEXED), complete: known.length <= MAX_INDEXED, builtAt: Date.now() };
    const paths: string[] = [];
    const queue = [''];
    while (queue.length && paths.length < MAX_INDEXED) {
      const directory = queue.shift() as string;
      const entries = await readdir(path.join(workspace, directory), { withFileTypes: true }).catch(() => []);
      for (const entry of entries) {
        const relative = directory ? `${directory}/${entry.name}` : entry.name;
        if (entry.isFile()) paths.push(relative);
        else if (entry.isDirectory() && entry.name !== '.git' && !GENERATED_DIRS.has(entry.name)) queue.push(relative);
      }
    }
    return { paths: paths.slice(0, MAX_INDEXED), complete: paths.length < MAX_INDEXED, builtAt: Date.now() };
  }
}

function byKindAndName(left: FileEntry, right: FileEntry): number {
  if (left.kind !== right.kind) return left.kind === 'dir' ? -1 : 1;
  return left.name.localeCompare(right.name, undefined, { numeric: true, sensitivity: 'base' });
}

function realpath(target: string): string | null {
  try {
    return realpathSync(target);
  } catch {
    return null;
  }
}

function resolveInside(root: string, relative: string): string | null {
  const target = realpath(path.resolve(root, relative));
  return target && (target === root || isInside(root, target)) ? target : null;
}

async function readHead(target: string, limit: number): Promise<Buffer> {
  const handle = await open(target, 'r');
  try {
    const buffer = Buffer.alloc(limit);
    let length = 0;
    while (length < limit) {
      const { bytesRead } = await handle.read(buffer, length, limit - length, length);
      if (!bytesRead) break;
      length += bytesRead;
    }
    return buffer.subarray(0, length);
  } finally {
    await handle.close();
  }
}

function readError(error: unknown): string {
  const code = (error as NodeJS.ErrnoException)?.code;
  if (code === 'EACCES' || code === 'EPERM') return 'You do not have permission to read this.';
  if (code === 'ENOENT') return 'It is no longer there.';
  return error instanceof Error ? error.message : String(error);
}

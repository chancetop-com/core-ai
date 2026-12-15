// Resolves the sessions directory of a workspace the way the engine does: the id in
// <workspace>/.core-ai/workspace.id owns a directory under ~/.core-ai/sessions, never the basename.
// A second workspace with the same basename gets a hashed directory, so a basename lookup would read
// another workspace's sessions (and report a count the engine's listing never shows).
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync, realpathSync, type Dirent } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const REGISTRY_FILE = 'workspaces.json';
const OWNER_FILE = 'owner.json';
const WORKSPACE_ID_FILE = 'workspace.id';
const SUBAGENT_INFIX = '~sub~';
const MAX_COLLISIONS = 1000;

type Owner = { id?: unknown; lastPath?: unknown };
type RegistryEntry = { dir?: unknown; lastPath?: unknown };
type Registry = { workspaces?: Record<string, RegistryEntry> };

export function sessionsBaseDir(home: string = os.homedir()): string {
  return path.join(home, '.core-ai', 'sessions');
}

/** The engine's listing skips subagent thread files; the desktop count has to agree with it. */
export function isSessionFile(name: string): boolean {
  return name.endsWith('.data') && !name.includes(SUBAGENT_INFIX);
}

export function sessionsDirOf(workspace: string, home: string = os.homedir()): string {
  const base = sessionsBaseDir(home);
  const basename = path.basename(workspace) || 'root';
  const id = readWorkspaceId(workspace);
  const registry = readRegistry(base);
  const entry = id ? registry.workspaces?.[id] : null;
  if (entry && typeof entry === 'object' && isCopy(entry, workspace)) {
    return path.join(base, detachedDirName(basename, id as string));
  }
  const registered = entry && typeof entry === 'object' ? text(entry.dir) : null;
  return path.join(base, registered ?? unclaimedDirName(base, basename, id, registry));
}

function text(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value.trim() : null;
}

function readJson<T>(file: string): T | null {
  try {
    if (!existsSync(file)) return null;
    return JSON.parse(readFileSync(file, 'utf8')) as T;
  } catch {
    return null;
  }
}

function readWorkspaceId(workspace: string): string | null {
  try {
    const file = path.join(workspace, '.core-ai', WORKSPACE_ID_FILE);
    if (!existsSync(file)) return null;
    return text(readFileSync(file, 'utf8'));
  } catch {
    return null;
  }
}

function readRegistry(base: string): Registry {
  const file = path.join(base, REGISTRY_FILE);
  if (!existsSync(file)) return { workspaces: {} };
  const parsed = readJson<Registry>(file);
  if (parsed) return { workspaces: parsed.workspaces && typeof parsed.workspaces === 'object' ? parsed.workspaces : {} };
  return rebuildRegistry(base);
}

/** The engine rebuilds an unreadable registry from the owner files; a lookup has to agree with it. */
function rebuildRegistry(base: string): Registry {
  const registry: Registry = { workspaces: {} };
  let entries: Dirent[] = [];
  try {
    entries = readdirSync(base, { withFileTypes: true });
  } catch {
    return registry;
  }
  for (const entry of entries) {
    if (!entry.isDirectory()) continue;
    const owner = readOwner(path.join(base, entry.name));
    const id = text(owner?.id);
    if (!id) continue;
    (registry.workspaces as Record<string, RegistryEntry>)[id] = { dir: entry.name, lastPath: owner?.lastPath };
  }
  return registry;
}

function readOwner(dir: string): Owner | null {
  return readJson<Owner>(path.join(dir, OWNER_FILE));
}

function canonical(workspace: string): string {
  try {
    return realpathSync(workspace);
  } catch {
    return path.resolve(workspace);
  }
}

/** The engine mints a new id for a copied project, so it owns no directory yet: never read the original's. */
function isCopy(entry: RegistryEntry, workspace: string): boolean {
  const lastPath = text(entry.lastPath);
  if (!lastPath || lastPath === canonical(workspace)) return false;
  try {
    return existsSync(lastPath);
  } catch {
    return false;
  }
}

function detachedDirName(basename: string, id: string): string {
  return `${basename}-${sha256Hex(id).slice(0, 8)}-detached`;
}

function unclaimedDirName(base: string, basename: string, id: string | null, registry: Registry): string {
  for (let collision = 0; collision < MAX_COLLISIONS; collision++) {
    const candidate = dirName(basename, id, collision);
    if (claimedByAnother(registry, candidate, id)) continue;
    const dir = path.join(base, candidate);
    if (!existsSync(dir)) return candidate;
    const owner = text(readOwner(dir)?.id);
    if (owner === null || (id !== null && owner === id)) return candidate;
  }
  return basename;
}

function dirName(basename: string, id: string | null, collision: number): string {
  if (collision <= 0) return basename;
  const hash = sha256Hex(id && id.trim() ? id : basename).slice(0, 8);
  return collision === 1 ? `${basename}-${hash}` : `${basename}-${hash}-${collision}`;
}

function claimedByAnother(registry: Registry, candidate: string, id: string | null): boolean {
  return Object.entries(registry.workspaces ?? {}).some(([key, entry]) => key !== id && text(entry?.dir) === candidate);
}

function sha256Hex(value: string): string {
  return createHash('sha256').update(value, 'utf8').digest('hex');
}

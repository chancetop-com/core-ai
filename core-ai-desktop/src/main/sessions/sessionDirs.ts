// Resolves the sessions directory of a workspace the way the engine does: the id in
// <workspace>/.core-ai/workspace.id owns a directory under ~/.core-ai/sessions, never the basename.
// A second workspace with the same basename gets a hashed directory, so a basename lookup would read
// another workspace's sessions (and report a count the engine's listing never shows).
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync, realpathSync, statSync, type Dirent } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const REGISTRY_FILE = 'workspaces.json';
const OWNER_FILE = 'owner.json';
const WORKSPACE_ID_FILE = 'workspace.id';
const SUBAGENT_INFIX = '~sub~';
const LLM_LOG_SUFFIX = '.llm.jsonl';
const LLM_BLOBS_SUFFIX = '.blobs';
const CONTENT_ENVELOPE_KEY = '__core_ai_content_v1';
const MAX_LLM_LOG_BYTES = 20 * 1024 * 1024;
const MAX_COLLISIONS = 1000;

type Owner = { id?: unknown; lastPath?: unknown };
type RegistryEntry = { dir?: unknown; lastPath?: unknown };
type Registry = { workspaces?: Record<string, RegistryEntry> };
export type WorkspaceSessionEntry = { id: string; updatedAt: number };

type LlmMessageEntry = { seq: number; role: string; payloadJson: string; blobRef: string | null };
type ParsedLlmLog = { eligibleTurnIds: Set<string>; messagesByTurn: Map<string, Map<number, LlmMessageEntry>> };

export function sessionsBaseDir(home: string = os.homedir()): string {
  return path.join(home, '.core-ai', 'sessions');
}

/** The engine's listing skips subagent thread files; the desktop count has to agree with it. */
export function isSessionFile(name: string): boolean {
  return name.endsWith('.data') && !name.includes(SUBAGENT_INFIX);
}

export function hasRecoverableLlmLog(sessionsDir: string, sessionId: string): boolean {
  const parsed = parseLlmLog(sessionsDir, sessionId);
  return parsed !== null && parsed.eligibleTurnIds.size > 0;
}

export function sessionExistsInDir(sessionsDir: string, sessionId: string): boolean {
  if (!sessionId || sessionId.includes(SUBAGENT_INFIX)) return false;
  if (existsSync(path.join(sessionsDir, `${sessionId}.data`))) return true;
  return hasRecoverableLlmLog(sessionsDir, sessionId);
}

export function listWorkspaceSessions(sessionsDir: string): WorkspaceSessionEntry[] {
  const updatedById = new Map<string, number>();
  const dataIds = new Set<string>();
  const llmCandidates: Array<{ id: string; updatedAt: number }> = [];
  for (const name of readdirSync(sessionsDir)) {
    if (isSessionFile(name)) {
      const id = name.slice(0, -5);
      const mtime = safeMtimeMs(path.join(sessionsDir, name));
      dataIds.add(id);
      updatedById.set(id, Math.max(updatedById.get(id) ?? 0, mtime));
      continue;
    }
    if (name.endsWith(LLM_LOG_SUFFIX) && !name.includes(SUBAGENT_INFIX)) {
      const id = name.slice(0, -LLM_LOG_SUFFIX.length);
      if (id) llmCandidates.push({ id, updatedAt: safeMtimeMs(path.join(sessionsDir, name)) });
    }
  }
  for (const candidate of llmCandidates) {
    if (dataIds.has(candidate.id)) {
      updatedById.set(candidate.id, Math.max(updatedById.get(candidate.id) ?? 0, candidate.updatedAt));
    } else if (hasRecoverableLlmLog(sessionsDir, candidate.id)) {
      updatedById.set(candidate.id, candidate.updatedAt);
    }
  }
  return Array.from(updatedById, ([id, updatedAt]) => ({ id, updatedAt }));
}

export function readFirstUserTextFromLlmLog(sessionsDir: string, sessionId: string): string | null {
  const parsed = parseLlmLog(sessionsDir, sessionId);
  if (!parsed || parsed.eligibleTurnIds.size === 0) return null;
  const userMessages: LlmMessageEntry[] = [];
  for (const turnId of parsed.eligibleTurnIds) {
    const turnMessages = parsed.messagesByTurn.get(turnId);
    if (!turnMessages) continue;
    for (const msg of turnMessages.values()) {
      if (msg.role.toLowerCase() === 'user') userMessages.push(msg);
    }
  }
  userMessages.sort((a, b) => a.seq - b.seq);
  for (const entry of userMessages) {
    const text = extractTextFromLlmEntry(sessionsDir, sessionId, entry);
    if (text) return text;
  }
  return null;
}

function safeMtimeMs(file: string): number {
  try {
    return statSync(file).mtimeMs;
  } catch {
    return 0;
  }
}

function parseLlmLog(sessionsDir: string, sessionId: string): ParsedLlmLog | null {
  if (!sessionId || sessionId.includes(SUBAGENT_INFIX)) return null;
  const file = path.join(sessionsDir, `${sessionId}${LLM_LOG_SUFFIX}`);
  try {
    if (!existsSync(file) || statSync(file).size > MAX_LLM_LOG_BYTES) return null;
    const raw = readFileSync(file, 'utf8');
    const messagesByTurn = new Map<string, Map<number, LlmMessageEntry>>();
    const commits: Array<{ turnId: string; firstSeq: number; lastSeq: number }> = [];
    const rewound = new Set<string>();
    let lastMessageTurnId = '';
    for (const line of raw.split('\n')) {
      const trimmed = line.trim();
      if (!trimmed) continue;
      let record: Record<string, unknown>;
      try {
        record = JSON.parse(trimmed) as Record<string, unknown>;
      } catch {
        continue;
      }
      const kind = typeof record.kind === 'string' ? record.kind : '';
      const turnId = typeof record.turn_id === 'string' ? record.turn_id : '';
      if (!turnId) continue;
      if (kind === 'llm_message') {
        const seq = typeof record.seq === 'number' ? record.seq : Number.NaN;
        const role = typeof record.role === 'string' ? record.role : '';
        const payloadJson = typeof record.payload_json === 'string' ? record.payload_json : '';
        const blobRef = typeof record.blob_ref === 'string' && record.blob_ref.trim() ? record.blob_ref : null;
        if (!Number.isFinite(seq) || !payloadJson) continue;
        let bySeq = messagesByTurn.get(turnId);
        if (!bySeq) {
          bySeq = new Map<number, LlmMessageEntry>();
          messagesByTurn.set(turnId, bySeq);
        }
        bySeq.set(seq, { seq, role, payloadJson, blobRef });
        lastMessageTurnId = turnId;
      } else if (kind === 'turn_commit') {
        const firstSeq = typeof record.first_llm_seq === 'number' ? record.first_llm_seq : Number.NaN;
        const lastSeq = typeof record.last_llm_seq === 'number' ? record.last_llm_seq : Number.NaN;
        if (Number.isFinite(firstSeq) && Number.isFinite(lastSeq) && firstSeq <= lastSeq) {
          commits.push({ turnId, firstSeq, lastSeq });
        }
      } else if (kind === 'turn_rewind') {
        rewound.add(turnId);
      }
    }
    // A process that died mid-turn leaves its last turn uncommitted; the engine reads that one as well.
    if (lastMessageTurnId && !commits.some((commit) => commit.turnId === lastMessageTurnId)) {
      const seqs = [...(messagesByTurn.get(lastMessageTurnId)?.keys() ?? [])];
      commits.push({ turnId: lastMessageTurnId, firstSeq: Math.min(...seqs), lastSeq: Math.max(...seqs) });
    }
    const eligibleTurnIds = new Set<string>();
    for (const commit of commits) {
      if (rewound.has(commit.turnId)) continue;
      const bySeq = messagesByTurn.get(commit.turnId);
      if (!bySeq) continue;
      let complete = true;
      for (let seq = commit.firstSeq; seq <= commit.lastSeq; seq++) {
        if (!bySeq.has(seq)) {
          complete = false;
          break;
        }
      }
      if (complete) eligibleTurnIds.add(commit.turnId);
    }
    return { eligibleTurnIds, messagesByTurn };
  } catch {
    return null;
  }
}

function extractTextFromLlmEntry(sessionsDir: string, sessionId: string, entry: LlmMessageEntry): string | null {
  if (entry.blobRef && !entry.blobRef.includes('/') && !entry.blobRef.includes('\\') && !entry.blobRef.includes('..')) {
    const blobFile = path.join(sessionsDir, `${sessionId}${LLM_BLOBS_SUFFIX}`, entry.blobRef);
    try {
      if (existsSync(blobFile)) {
        const blobRaw = readFileSync(blobFile, 'utf8');
        try {
          const parsedBlob = JSON.parse(blobRaw) as Record<string, unknown>;
          if (parsedBlob && Array.isArray(parsedBlob[CONTENT_ENVELOPE_KEY])) {
            const text = extractFirstText(parsedBlob[CONTENT_ENVELOPE_KEY]);
            if (text) return text;
          }
        } catch {
          // plain text externalized blob
        }
        const trimmed = blobRaw.trim();
        if (trimmed) return trimmed.slice(0, 80);
      }
    } catch {
      // fall through to inline payload
    }
  }
  try {
    const parsed = JSON.parse(entry.payloadJson) as { content?: unknown };
    return extractFirstText(parsed?.content);
  } catch {
    return null;
  }
}

function extractFirstText(content: unknown): string | null {
  if (typeof content === 'string') {
    return content.trim() ? content.trim().slice(0, 80) : null;
  }
  if (!Array.isArray(content)) return null;
  for (const part of content as Array<{ type?: unknown; text?: unknown }>) {
    if (String(part?.type ?? '').toLowerCase() === 'text' && typeof part?.text === 'string' && part.text.trim()) {
      return part.text.trim().slice(0, 80);
    }
  }
  return null;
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

/** Reverse lookup: which workspace each directory under ~/.core-ai/sessions belongs to, by its last known path. */
export function workspacesBySessionsDir(home: string = os.homedir()): Map<string, string> {
  const base = sessionsBaseDir(home);
  const workspaces = new Map<string, string>();
  for (const registry of [rebuildRegistry(base), readRegistry(base)]) {
    for (const entry of Object.values(registry.workspaces ?? {})) {
      const dir = text(entry?.dir);
      const lastPath = text(entry?.lastPath);
      if (dir && lastPath) workspaces.set(dir, lastPath);
    }
  }
  return workspaces;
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

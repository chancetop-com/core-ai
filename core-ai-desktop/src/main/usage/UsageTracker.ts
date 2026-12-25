// Keeps the local usage ledger in step with the session transcripts on disk and turns it into the
// report the Usage page draws. Covers every workspace on this computer, app and terminal alike.
import { existsSync, readFileSync, type Dirent } from 'node:fs';
import { readdir, stat } from 'node:fs/promises';
import path from 'node:path';
import {
  bucketIndex,
  bucketStarts,
  emptyTotals,
  normalizeRange,
  rangeStart,
  totalTokens,
  type UsageBreakdownRow,
  type UsageProject,
  type UsageQuery,
  type UsageReport,
  type UsageRequest,
  type UsageStatus,
  type UsageTotals,
} from '../../shared/usage';
import { sessionExistsInDir, sessionsBaseDir, sessionsDirOf, workspacesBySessionsDir } from '../sessions/sessionDirs';
import { readTurnRecords } from './transcriptUsage';
import type { StoredTurn, UsageStore } from './UsageStore';

export interface UsageTrackerOptions {
  store: UsageStore;
  home: string;
  /** Workspaces open in this app; only their sessions can be opened from the report. */
  knownWorkspaces: () => string[];
  sessionTitle: (workspace: string, sessionId: string) => string | null;
  isRunning: (workspace: string, sessionId: string) => boolean;
  /** The connection a session without its own model pick runs on right now. */
  defaultConnection: () => string | null;
  /** Connections that may have served this model; only a sole candidate names an older turn's connection. */
  connectionsOffering: (model: string) => string[];
  connectionLabel: (connectionId: string) => string | null;
  onChanged: () => void;
  log: (line: string) => void;
  now?: () => number;
}

const TRANSCRIPT_SUFFIX = '.events.jsonl';
const SUBAGENT_INFIX = '~sub~';
/** A turn this fresh ran on the settings in force now; for an older one the default may have changed since. */
const LIVE_WINDOW_MS = 10 * 60 * 1000;
const DEFAULT_REQUEST_LIMIT = 20;
const MAX_REQUEST_LIMIT = 500;

type SessionModels = Record<string, { connectionId?: unknown; provider?: unknown; model?: unknown }>;

export class UsageTracker {
  private readonly now: () => number;
  private syncing: Promise<void> | null = null;
  private timer: NodeJS.Timeout | null = null;

  constructor(private readonly options: UsageTrackerOptions) {
    this.now = options.now ?? Date.now;
  }

  /** The engine writes the transcript line around the same moment it emits the event, so read a beat later. */
  schedule(delayMs = 1_000): void {
    if (this.options.store.isClosed) return;
    if (this.timer) clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      this.timer = null;
      void this.sync().catch((error: unknown) => {
        this.options.log(`sync failed: ${error instanceof Error ? error.message : String(error)}`);
      });
    }, delayMs);
    this.timer.unref?.();
  }

  /** Concurrent callers wait for the pass in flight and then share one more: theirs may have started too early. */
  async sync(): Promise<void> {
    const previous = this.syncing;
    if (previous) {
      await previous.catch(() => undefined);
      if (this.syncing && this.syncing !== previous) return this.syncing;
    }
    const pass = this.scan().finally(() => {
      if (this.syncing === pass) this.syncing = null;
    });
    this.syncing = pass;
    return pass;
  }

  async report(query: UsageQuery): Promise<UsageReport> {
    await this.sync();
    const now = this.now();
    const range = normalizeRange(query.range);
    const project = typeof query.project === 'string' && query.project ? query.project : null;
    const { store } = this.options;
    const turns = store.turns(rangeStart(range, now), project);
    const { unit, starts } = bucketStarts(range, now, store.firstUsedAt(project));

    const totals = emptyTotals();
    const buckets = starts.map((start) => ({ start, ...emptyTotals() }));
    const connections = new Map<string | null, UsageTotals>();
    const modelsOf = new Map<string | null, Map<string | null, UsageTotals>>();
    const projects = new Map<string | null, UsageTotals>();
    for (const turn of turns) {
      const bucket = buckets[bucketIndex(starts, turn.startedAt)];
      const models = modelsOf.get(turn.connection) ?? new Map<string | null, UsageTotals>();
      modelsOf.set(turn.connection, models);
      const groups = [totals, bucket, groupOf(connections, turn.connection), groupOf(models, turn.model), groupOf(projects, turn.dir)];
      for (const group of groups) if (group) addTurn(group, turn);
    }

    const allProjects = this.projects();
    const workspaceOf = new Map(allProjects.map((entry) => [entry.key, entry.workspace]));
    return {
      range,
      unit,
      totals,
      buckets,
      sources: breakdown(connections, (key) => this.options.connectionLabel(key) ?? key)
        .map((source) => ({ ...source, models: breakdown(modelsOf.get(source.key) ?? new Map(), (key) => key) })),
      projects: breakdown(projects, (key) => workspaceOf.get(key) ?? null),
      allProjects,
      requests: this.requests(turns.slice(0, requestLimit(query.requestLimit)), workspaceOf),
    };
  }

  close(): void {
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    this.options.store.close();
  }

  private async scan(): Promise<void> {
    const { store, home } = this.options;
    const base = sessionsBaseDir(home);
    store.rememberProjects(workspacesBySessionsDir(home));
    let changed = false;
    for (const entry of await listDir(base)) {
      if (!entry.isDirectory()) continue;
      const sessionsDir = path.join(base, entry.name);
      let models: SessionModels | null = null;
      for (const file of await listDir(sessionsDir)) {
        // Subagent tokens are already part of the turn that spawned them.
        if (!file.name.endsWith(TRANSCRIPT_SUFFIX) || file.name.includes(SUBAGENT_INFIX)) continue;
        const source = { dir: entry.name, sessionId: file.name.slice(0, -TRANSCRIPT_SUFFIX.length) };
        try {
          const { size } = await stat(path.join(sessionsDir, file.name));
          const seen = store.progress(source);
          if (seen && seen.size === size) continue;
          const from = seen && seen.offset <= size ? seen.offset : 0;
          const { records, offset } = await readTurnRecords(path.join(sessionsDir, file.name), from);
          if (store.isClosed) return;
          models ??= readSessionModels(sessionsDir);
          const picked = models[source.sessionId];
          store.apply(source, records, { offset, size }, (model, at) => this.connectionOf(picked, model, at));
          if (records.length) changed = true;
        } catch (error) {
          // A session deleted mid-scan, or one unreadable file, must not hide the usage of the others.
          if ((error as NodeJS.ErrnoException)?.code !== 'ENOENT') {
            this.options.log(`skipped ${entry.name}/${file.name}: ${error instanceof Error ? error.message : String(error)}`);
          }
          if (store.isClosed) return;
        }
      }
    }
    if (changed) this.options.onChanged();
  }

  private connectionOf(picked: SessionModels[string] | undefined, model: string | null, startedAt: number): string | null {
    const pickedId = connectionId(picked?.connectionId) ?? connectionId(picked?.provider);
    if (pickedId) {
      if (model === null || picked?.model === model) return pickedId;
    } else if (this.now() - startedAt < LIVE_WINDOW_MS) {
      return connectionId(this.options.defaultConnection());
    }
    const offering = model === null ? [] : this.options.connectionsOffering(model);
    return offering.length === 1 ? connectionId(offering[0]) : null;
  }

  private projects(): UsageProject[] {
    // The path the user opened wins over the engine's canonical one, so it matches the sidebar.
    const known = new Map(this.options.knownWorkspaces().map((workspace) =>
      [path.basename(sessionsDirOf(workspace, this.options.home)), workspace]));
    return this.options.store.projects().map(({ dir, workspace }) => ({ key: dir, workspace: known.get(dir) ?? workspace }));
  }

  private requests(turns: StoredTurn[], workspaceOf: Map<string, string | null>): UsageRequest[] {
    const base = sessionsBaseDir(this.options.home);
    const known = new Set(this.options.knownWorkspaces());
    const sessions = new Map<string, { title: string | null; exists: boolean }>();
    return turns.map((turn) => {
      const workspace = workspaceOf.get(turn.dir) ?? null;
      const id = `${turn.dir}/${turn.sessionId}`;
      let session = sessions.get(id);
      if (!session) {
        const exists = sessionExistsInDir(path.join(base, turn.dir), turn.sessionId);
        session = { exists, title: exists && workspace ? this.options.sessionTitle(workspace, turn.sessionId) : null };
        sessions.set(id, session);
      }
      return {
        id: `${id}/${turn.turnId}`,
        sessionId: turn.sessionId,
        title: session.title,
        project: { key: turn.dir, workspace },
        model: turn.model,
        connection: turn.connection ? this.options.connectionLabel(turn.connection) ?? turn.connection : null,
        automatic: turn.automatic,
        status: this.statusOf(turn, workspace),
        startedAt: turn.startedAt,
        durationMs: turn.durationMs,
        inputTokens: turn.inputTokens,
        outputTokens: turn.outputTokens,
        cachedTokens: turn.cachedTokens,
        costUsd: turn.costUsd,
        openable: session.exists && workspace !== null && known.has(workspace),
      };
    });
  }

  private statusOf(turn: StoredTurn, workspace: string | null): UsageStatus {
    if (turn.status) return turn.status;
    const running = !turn.superseded && workspace !== null && this.options.isRunning(workspace, turn.sessionId);
    return running ? 'running' : 'unfinished';
  }
}

function groupOf(groups: Map<string | null, UsageTotals>, key: string | null): UsageTotals {
  let group = groups.get(key);
  if (!group) {
    group = emptyTotals();
    groups.set(key, group);
  }
  return group;
}

function addTurn(totals: UsageTotals, turn: StoredTurn): void {
  totals.requests++;
  if (turn.automatic) totals.automatic++;
  totals[turn.status ?? 'open']++;
  totals.inputTokens += turn.inputTokens;
  totals.outputTokens += turn.outputTokens;
  totals.cachedTokens += turn.cachedTokens;
  totals.costUsd += turn.costUsd;
  if (turn.costUsd === 0 && totalTokens(turn) > 0) totals.unpriced++;
}

function breakdown(groups: Map<string | null, UsageTotals>, label: (key: string) => string | null): UsageBreakdownRow[] {
  return [...groups]
    .map(([key, totals]) => ({ key, label: key === null ? null : label(key), ...totals }))
    .sort((a, b) => totalTokens(b) - totalTokens(a) || b.requests - a.requests);
}

function requestLimit(value: unknown): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) return DEFAULT_REQUEST_LIMIT;
  return Math.max(1, Math.min(Math.round(value), MAX_REQUEST_LIMIT));
}

/** Same normalization as the engine's SessionModelStore: the server connection has a legacy name. */
function connectionId(value: unknown): string | null {
  if (typeof value !== 'string' || !value.trim()) return null;
  const id = value.trim().toLowerCase();
  return id === 'litellm' ? 'server' : id;
}

function readSessionModels(sessionsDir: string): SessionModels {
  try {
    const file = path.join(sessionsDir, 'models.json');
    if (!existsSync(file)) return {};
    const parsed: unknown = JSON.parse(readFileSync(file, 'utf8'));
    return parsed && typeof parsed === 'object' ? parsed as SessionModels : {};
  } catch {
    return {};
  }
}

async function listDir(dir: string): Promise<Dirent[]> {
  try {
    return await readdir(dir, { withFileTypes: true });
  } catch {
    return [];
  }
}

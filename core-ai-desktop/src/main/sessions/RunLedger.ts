// Which local sessions are working right now, kept on disk. A fresh launch reads it to learn what the
// last one left unfinished, so a change is written the moment it happens: a crash, a power loss and a
// Windows logoff never reach the quit handlers.
import { mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { normalizeWorkspaceKey } from '../engine/EngineSupervisor';

export interface LedgerRun {
  /** The exact string the engine was started with: the renderer matches events by it. */
  workspace: string;
  sessionId: string;
  taskRunId: string;
  /** Last time an engine was seen holding this run. */
  lastActiveAt: number;
  /** Launches that could not hand this run back to an engine. */
  attempts: number;
}

export interface RunLedgerOptions {
  file: string;
  log?: (line: string) => void;
  now?: () => number;
}

/**
 * Request ids of runs the IM bridge starts carry this prefix. OCG redelivers an unanswered message
 * after a restart, which already runs it again, so continuing the run here would answer it twice.
 * Messages the bridge finds too old to run are not picked up again either; the sender is told.
 */
export const CHANNEL_REQUEST_PREFIX = 'channel:';

const FILE_VERSION = 1;
const TOUCH_INTERVAL_MS = 60_000;
const MAX_ENDED = 200;

function keyOf(workspace: string, sessionId: string): string {
  return `${normalizeWorkspaceKey(workspace)}\u0000${sessionId}`;
}

/**
 * Whether somebody still owes this run work. A turn in flight decides on its own: the disposition is left
 * over from the turn before it, so a run the user stopped once and then talked to again still says cancelled.
 */
function isWorking(event: Record<string, unknown>): boolean {
  if (text(event.request_id).startsWith(CHANNEL_REQUEST_PREFIX)) return false;
  if (text(event.execution_id) || event.state === 'registered') return true;
  return event.state === 'awaiting_async' && text(event.root_disposition) !== 'cancelled';
}

function text(value: unknown): string {
  return typeof value === 'string' ? value : '';
}

export class RunLedger {
  private readonly runs = new Map<string, LedgerRun>();
  private readonly now: () => number;
  /** Events of one run can overtake each other; a late state must not bring an ended run back. */
  private readonly ended = new Set<string>();
  /** Runs working in an engine of this app run; the others are only waiting to be continued. */
  private readonly live = new Set<string>();
  private lastTouchSavedAt = 0;

  constructor(private readonly options: RunLedgerOptions) {
    this.now = options.now ?? Date.now;
    this.load();
  }

  list(workspace?: string): LedgerRun[] {
    const target = workspace === undefined ? null : normalizeWorkspaceKey(workspace);
    return [...this.runs.values()]
      .filter((run) => target === null || normalizeWorkspaceKey(run.workspace) === target)
      .map((run) => ({ ...run }));
  }

  /** True while this exact run is still the session's unfinished one. */
  holds(run: LedgerRun): boolean {
    return this.runs.get(keyOf(run.workspace, run.sessionId))?.taskRunId === run.taskRunId;
  }

  /** True while an engine of this app run is working on this exact run. */
  isLive(run: LedgerRun): boolean {
    return this.live.has(run.taskRunId);
  }

  /** Drops this exact run; a newer run of the same session stays. */
  settle(run: LedgerRun): void {
    if (!this.holds(run)) return;
    this.runs.delete(keyOf(run.workspace, run.sessionId));
    this.save();
  }

  /** Records a launch that could not hand the run back; returns how many there have been. */
  recordFailure(run: LedgerRun): number {
    const held = this.runs.get(keyOf(run.workspace, run.sessionId));
    if (!held || held.taskRunId !== run.taskRunId) return 0;
    held.attempts += 1;
    this.save();
    return held.attempts;
  }

  /** The engine of this workspace is gone, and whatever it was still working on is cut off. */
  engineStopped(workspace: string): void {
    for (const run of this.list(workspace)) this.live.delete(run.taskRunId);
  }

  /** Called from the engine notification fan-out, for every workspace. */
  onEngineEvent(workspace: string, method: string, params: Record<string, unknown>): void {
    if (method === 'engine/heartbeat') {
      this.touch(workspace);
      return;
    }
    if (method !== 'session/lifecycle') return;
    const sessionId = text(params.sessionId);
    const event = params.event && typeof params.event === 'object' ? params.event as Record<string, unknown> : null;
    const taskRunId = text(event?.task_run_id);
    if (!sessionId || !event || !taskRunId) return;
    if (event.type === 'task_run.ended') this.onEnded(workspace, sessionId, taskRunId, event);
    else this.onState(workspace, sessionId, taskRunId, event);
  }

  private onState(workspace: string, sessionId: string, taskRunId: string, event: Record<string, unknown>): void {
    // A queued run waits behind the one the ledger already holds.
    if (event.state === 'queued' || this.ended.has(taskRunId)) return;
    const key = keyOf(workspace, sessionId);
    const held = this.runs.get(key);
    if (isWorking(event)) {
      this.live.add(taskRunId);
      if (held?.taskRunId === taskRunId) return;
      this.runs.set(key, { workspace, sessionId, taskRunId, lastActiveAt: this.now(), attempts: 0 });
      this.save();
      return;
    }
    this.live.delete(taskRunId);
    if (held?.taskRunId !== taskRunId) return;
    this.runs.delete(key);
    this.save();
  }

  private onEnded(workspace: string, sessionId: string, taskRunId: string, event: Record<string, unknown>): void {
    this.rememberEnded(taskRunId);
    this.live.delete(taskRunId);
    const key = keyOf(workspace, sessionId);
    const held = this.runs.get(key);
    if (held?.taskRunId !== taskRunId) return;
    // The engine is going away with the run still open: this is exactly what a later start continues.
    if (text(event.outcome) === 'interrupted' && text(event.reason) === 'session_closed') held.lastActiveAt = this.now();
    else this.runs.delete(key);
    this.save();
  }

  private rememberEnded(taskRunId: string): void {
    this.ended.add(taskRunId);
    if (this.ended.size <= MAX_ENDED) return;
    const oldest = this.ended.values().next().value;
    if (oldest) this.ended.delete(oldest);
  }

  /** A run can work for hours without changing state; heartbeats keep its age honest after a crash. */
  private touch(workspace: string): void {
    const target = normalizeWorkspaceKey(workspace);
    const now = this.now();
    let touched = false;
    for (const run of this.runs.values()) {
      if (normalizeWorkspaceKey(run.workspace) !== target || !this.live.has(run.taskRunId)) continue;
      run.lastActiveAt = now;
      touched = true;
    }
    if (!touched || now - this.lastTouchSavedAt < TOUCH_INTERVAL_MS) return;
    this.lastTouchSavedAt = now;
    this.save();
  }

  private load(): void {
    let parsed: { version?: unknown; runs?: unknown };
    try {
      parsed = JSON.parse(readFileSync(this.options.file, 'utf8')) as typeof parsed;
    } catch {
      return; // first run, or a file that cannot be trusted
    }
    if (parsed?.version !== FILE_VERSION || !Array.isArray(parsed.runs)) return;
    for (const value of parsed.runs as Array<Partial<LedgerRun> | null>) {
      const workspace = text(value?.workspace);
      const sessionId = text(value?.sessionId);
      const taskRunId = text(value?.taskRunId);
      if (!value || !workspace || !sessionId || !taskRunId) continue;
      this.runs.set(keyOf(workspace, sessionId), {
        workspace,
        sessionId,
        taskRunId,
        lastActiveAt: Number.isFinite(value.lastActiveAt) ? Number(value.lastActiveAt) : 0,
        attempts: Number.isFinite(value.attempts) ? Number(value.attempts) : 0,
      });
    }
  }

  private save(): void {
    try {
      mkdirSync(path.dirname(this.options.file), { recursive: true });
      const temporary = `${this.options.file}.tmp`;
      writeFileSync(temporary, JSON.stringify({ version: FILE_VERSION, runs: [...this.runs.values()] }, null, 2), 'utf8');
      renameSync(temporary, this.options.file);
    } catch (error) {
      // Losing the ledger only costs the automatic continue; it must never break the turn itself.
      this.options.log?.(`could not write ${this.options.file}: ${error instanceof Error ? error.message : String(error)}`);
    }
  }
}

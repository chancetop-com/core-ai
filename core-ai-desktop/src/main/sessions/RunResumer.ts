// Hands runs that an engine stop cut off back to an engine: on launch whatever the last app run left
// unfinished, and after an in-app engine restart the runs that restart killed. The engine has the last
// word on each one — a run the user stopped, or a session that has moved on, is skipped there.
import { normalizeWorkspaceKey } from '../engine/EngineSupervisor';
import type { LedgerRun, RunLedger } from './RunLedger';

/** Reported by engines that can continue an interrupted run; an older engine is left alone. */
export const CONTINUE_CAPABILITY = 'session_continue_v1';

export interface ContinuedRun {
  workspace: string;
  sessionId: string;
  title: string | null;
  interruptedRunId: string;
  taskRunId: string;
  runGeneration: number;
}

export interface FailedRun {
  workspace: string;
  sessionId: string;
  title: string | null;
  error: string;
}

export interface ResumeReport {
  id: number;
  continued: ContinuedRun[];
  failed: FailedRun[];
}

export interface RunResumerOptions {
  ledger: RunLedger;
  /** The user's switch, read when a pass starts. */
  enabled: () => boolean;
  workspaceExists: (workspace: string) => boolean;
  /** Starts the engine when needed and resolves with the capabilities it reported. */
  startEngine: (workspace: string) => Promise<string[]>;
  callEngine: (workspace: string, method: string, params: Record<string, unknown>) => Promise<unknown>;
  sessionTitle?: (workspace: string, sessionId: string) => string | null;
  /** Fired for each continued run before the next one starts. */
  onContinued?: (run: ContinuedRun) => Promise<void> | void;
  onReport?: (report: ResumeReport) => void;
  /** Fired after every pass, whatever it did: runs it left alone will not be continued any more. */
  onSettled?: () => void;
  log: (line: string) => void;
  now?: () => number;
  sleep?: (ms: number) => Promise<void>;
}

/** Work older than this waits for the user: what it assumed about the project has likely changed. */
const MAX_AGE_MS = 24 * 60 * 60 * 1000;
/** Launches that may fail to hand one run back before the ledger gives up on it. */
const MAX_ATTEMPTS = 3;
/** The previous app run may still be closing its engine, which holds the workspace lock until it exits. */
const ENGINE_RETRY_DELAYS_MS = [2_000, 5_000, 10_000];
/** Several settings can restart engines back to back; one pass covers all of them. */
const RESTART_SETTLE_MS = 1_500;
const MCP_POLL_MS = 1_000;
const MCP_WAIT_MS = 20_000;
const MCP_PENDING_STATES = new Set(['NOT_CONNECTED', 'CONNECTING', 'RECONNECTING']);
/** Trying again on the next launch cannot change these answers. */
const FINAL_ERROR_CODES = new Set(['SESSION_NOT_FOUND', 'SESSION_CORRUPT', 'SESSION_NEWER_VERSION', 'TRUST_REQUIRED']);

function errorText(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}

function errorCode(error: unknown): string {
  const code = (error as { data?: { code?: unknown } } | null)?.data?.code;
  return typeof code === 'string' ? code : '';
}

export class RunResumer {
  private readonly now: () => number;
  private readonly sleep: (ms: number) => Promise<void>;
  private readonly restarts = new Map<string, { timer: ReturnType<typeof setTimeout>; cutOff: Map<string, LedgerRun> }>();
  private tail: Promise<void> = Promise.resolve();
  private stopped = false;
  private reports = 0;
  private latest: ResumeReport | null = null;

  constructor(private readonly options: RunResumerOptions) {
    this.now = options.now ?? Date.now;
    this.sleep = options.sleep ?? ((ms) => new Promise((resolve) => setTimeout(resolve, ms)));
  }

  /** The newest report, for a window that was not listening yet when it was published. */
  lastReport(): ResumeReport | null {
    return this.latest;
  }

  stop(): void {
    this.stopped = true;
    for (const restart of this.restarts.values()) clearTimeout(restart.timer);
    this.restarts.clear();
  }

  /** Continues these runs. Passes queue up, so one session is never handed over twice at once. */
  resume(runs: LedgerRun[]): Promise<void> {
    const pass = this.tail.then(() => this.pass(runs)).catch((error) => {
      this.options.log(`resume pass failed: ${errorText(error)}`);
    }).then(() => {
      if (!this.stopped) this.options.onSettled?.();
    });
    this.tail = pass;
    return pass;
  }

  /** An engine stopped while the app keeps running: its unfinished runs go to the engine that replaces it. */
  engineStopped(workspace: string): void {
    if (this.stopped) return;
    const key = normalizeWorkspaceKey(workspace);
    const pending = this.restarts.get(key);
    // Remember what was cut off now: by the time the pass runs, the new engine may have work of its own.
    const cutOff = pending?.cutOff ?? new Map<string, LedgerRun>();
    for (const run of this.options.ledger.list(workspace)) cutOff.set(run.taskRunId, run);
    if (cutOff.size === 0) return;
    if (pending) clearTimeout(pending.timer);
    const timer = setTimeout(() => {
      this.restarts.delete(key);
      void this.resume([...cutOff.values()]);
    }, RESTART_SETTLE_MS);
    timer.unref?.();
    this.restarts.set(key, { timer, cutOff });
  }

  private async pass(runs: LedgerRun[]): Promise<void> {
    const report: ResumeReport = { id: 0, continued: [], failed: [] };
    const byWorkspace = new Map<string, LedgerRun[]>();
    for (const run of runs) {
      if (this.stopped) return;
      if (!this.isDue(run)) continue;
      byWorkspace.set(run.workspace, [...(byWorkspace.get(run.workspace) ?? []), run]);
    }
    for (const [workspace, due] of byWorkspace) {
      await this.resumeWorkspace(workspace, due, report);
      if (this.stopped) return;
    }
    if (report.continued.length === 0 && report.failed.length === 0) return;
    this.reports += 1;
    this.latest = { ...report, id: this.reports };
    this.options.onReport?.(this.latest);
  }

  private isDue(run: LedgerRun): boolean {
    const { ledger } = this.options;
    if (!ledger.holds(run)) return false;
    let reason = '';
    if (!this.options.enabled()) reason = 'automatic continue is off';
    else if (this.now() - run.lastActiveAt > MAX_AGE_MS) reason = 'it stopped more than a day ago';
    else if (!this.options.workspaceExists(run.workspace)) reason = 'its workspace is gone';
    if (!reason) return true;
    this.options.log(`left ${run.sessionId} interrupted: ${reason}`);
    ledger.settle(run);
    return false;
  }

  private async resumeWorkspace(workspace: string, runs: LedgerRun[], report: ResumeReport): Promise<void> {
    let capabilities: string[];
    try {
      capabilities = await this.startEngine(workspace);
    } catch (error) {
      if (this.stopped) return;
      for (const run of runs) this.fail(run, error, report);
      return;
    }
    if (this.stopped) return;
    if (!capabilities.includes(CONTINUE_CAPABILITY)) {
      this.options.log(`the engine for ${workspace} cannot continue interrupted runs`);
      for (const run of runs) this.options.ledger.settle(run);
      return;
    }
    if (capabilities.includes('mcp_management_v1')) await this.waitForMcp(workspace);
    for (const run of runs) {
      if (this.stopped) return;
      await this.continueRun(run, report);
    }
  }

  private async startEngine(workspace: string): Promise<string[]> {
    for (let attempt = 0; ; attempt += 1) {
      try {
        return await this.options.startEngine(workspace);
      } catch (error) {
        if (this.stopped || attempt >= ENGINE_RETRY_DELAYS_MS.length) throw error;
        this.options.log(`engine for ${workspace} is not ready, retrying: ${errorText(error)}`);
        await this.sleep(ENGINE_RETRY_DELAYS_MS[attempt]);
        if (this.stopped) throw error;
      }
    }
  }

  /** A run that starts before its MCP servers connect does not see their tools and may conclude they are gone. */
  private async waitForMcp(workspace: string): Promise<void> {
    const deadline = this.now() + MCP_WAIT_MS;
    while (!this.stopped && this.now() < deadline) {
      let servers: Array<{ state?: unknown }>;
      try {
        const status = await this.options.callEngine(workspace, 'mcp/status', {}) as { servers?: unknown };
        servers = Array.isArray(status?.servers) ? status.servers as Array<{ state?: unknown }> : [];
      } catch (error) {
        this.options.log(`mcp status unavailable for ${workspace}: ${errorText(error)}`);
        return;
      }
      if (!servers.some((server) => MCP_PENDING_STATES.has(String(server?.state ?? '')))) return;
      await this.sleep(MCP_POLL_MS);
    }
  }

  private async continueRun(run: LedgerRun, report: ResumeReport): Promise<void> {
    // The user may have sent something new to this session while its engine was starting.
    if (!this.options.ledger.holds(run)) return;
    let result: Record<string, unknown> | null;
    try {
      result = await this.options.callEngine(run.workspace, 'session/continue', {
        sessionId: run.sessionId,
        taskRunId: run.taskRunId,
      }) as Record<string, unknown> | null;
    } catch (error) {
      if (!this.stopped) this.fail(run, error, report);
      return;
    }
    // Still working after all: the entry is what brings it back after the next stop.
    if (result?.status === 'skipped' && result.reason === 'running' && this.options.ledger.isLive(run)) return;
    this.options.ledger.settle(run);
    if (result?.status !== 'continued') {
      this.options.log(`left ${run.sessionId} interrupted: ${String(result?.reason ?? 'the engine skipped it')}`);
      return;
    }
    const taskRun = (result.taskRun ?? {}) as Record<string, unknown>;
    const continued: ContinuedRun = {
      workspace: run.workspace,
      sessionId: run.sessionId,
      title: this.titleOf(run),
      interruptedRunId: run.taskRunId,
      taskRunId: String(taskRun.taskRunId ?? ''),
      runGeneration: Number(taskRun.runGeneration ?? 0),
    };
    report.continued.push(continued);
    this.options.log(`continued ${run.sessionId} (${run.taskRunId} -> ${continued.taskRunId})`);
    try {
      await this.options.onContinued?.(continued);
    } catch (error) {
      this.options.log(`follow-up for ${run.sessionId} failed: ${errorText(error)}`);
    }
  }

  private fail(run: LedgerRun, error: unknown, report: ResumeReport): void {
    const { ledger } = this.options;
    if (!ledger.holds(run)) return;
    const detail = errorText(error);
    const attempts = ledger.recordFailure(run);
    this.options.log(`could not continue ${run.sessionId} (attempt ${attempts}): ${detail}`);
    if (attempts >= MAX_ATTEMPTS || FINAL_ERROR_CODES.has(errorCode(error))) ledger.settle(run);
    // The user deleted it; there is nothing to tell them.
    if (errorCode(error) === 'SESSION_NOT_FOUND') return;
    report.failed.push({ workspace: run.workspace, sessionId: run.sessionId, title: this.titleOf(run), error: detail });
  }

  private titleOf(run: LedgerRun): string | null {
    return this.options.sessionTitle?.(run.workspace, run.sessionId) ?? null;
  }
}

// OS-native session-completion notifications shown while the desktop window is in the background.
// Kept free of Electron imports so event filtering, deduplication, and formatting stay unit-testable.
import { approvalStopStatus, formatCompletionNotice, isApprovalStopReason, type CompletionNotice } from './CompletionNotifier';

export interface SystemNotice {
  title: string;
  body: string;
}

export interface SystemNotifierOptions {
  /** Global user toggle (defaults to enabled). */
  isEnabled: () => boolean;
  /** True when the window is visible, unminimized, and focused; notifications only fire when false. */
  isWindowActive: () => boolean;
  sessionTitle: (workspace: string, sessionId: string) => string | null;
  /** Displays the OS notification; onClick must be invoked when the user activates it. */
  notify: (notice: SystemNotice, onClick: () => void) => void;
  /** Brings the window to the foreground and navigates to the target session. */
  openSession: (workspace: string, sessionId: string) => void;
  log: (line: string) => void;
  now?: () => number;
}

const MAX_TITLE_LENGTH = 80;
const MAX_SENT_KEYS = 200;
const UNTURNED_DEDUPE_WINDOW_MS = 5_000;

function truncateTitle(value: string | null | undefined): string {
  const text = (value ?? '').replace(/\s+/g, ' ').trim();
  if (!text) return 'session';
  return text.length <= MAX_TITLE_LENGTH ? text : `${text.slice(0, MAX_TITLE_LENGTH)}...`;
}

function completionStatus(event: Record<string, unknown>): string {
  let status = event.max_turns_reached === true ? 'stopped at max turns' : 'completed';
  if (event.budget_exhausted === true) status += ' · budget exhausted';
  return status;
}

/** Splits formatCompletionNotice into a notification title (truncated) and body lines. */
export function formatSystemNotice(notice: CompletionNotice): SystemNotice {
  const shortTitle = truncateTitle(notice.title);
  const full = formatCompletionNotice({ ...notice, title: shortTitle });
  const newlineIndex = full.indexOf('\n');
  if (newlineIndex === -1) return { title: full, body: '' };
  return {
    title: full.slice(0, newlineIndex),
    body: full.slice(newlineIndex + 1),
  };
}

export class SystemNotifier {
  private readonly turnStarted = new Map<string, number>();
  private readonly sent = new Set<string>();
  private readonly lastUnturnedAt = new Map<string, number>();
  private readonly now: () => number;

  constructor(private readonly options: SystemNotifierOptions) {
    this.now = options.now ?? Date.now;
  }

  /** Called from the engine notification fan-out; never throws into the RPC loop. */
  onEngineEvent(workspace: string, method: string, params: Record<string, unknown>): void {
    if (method !== 'session/event') return;
    const sessionId = typeof params.sessionId === 'string' ? params.sessionId : '';
    const rawEvent = params.event;
    if (!sessionId || !rawEvent || typeof rawEvent !== 'object') return;
    const event = rawEvent as Record<string, unknown>;
    const type = typeof event.type === 'string' ? event.type : '';
    const turnKey = `${workspace}\u0000${sessionId}`;
    const timestamp = this.now();

    if (type === 'status_change') {
      if (String(event.status ?? '').toLowerCase() === 'running') this.turnStarted.set(turnKey, timestamp);
      else this.turnStarted.delete(turnKey);
      return;
    }
    if (type !== 'turn_complete' && type !== 'error') return;
    const startedAt = this.turnStarted.get(turnKey);
    this.turnStarted.delete(turnKey);
    const cancelReason = typeof event.cancel_reason === 'string' ? event.cancel_reason : '';
    const cancelDetail = typeof event.cancel_detail === 'string' ? event.cancel_detail : null;
    const approvalStopped = type === 'turn_complete' && event.cancelled === true && isApprovalStopReason(cancelReason);
    if (type === 'turn_complete' && event.cancelled === true && !approvalStopped) return;
    if (!this.options.isEnabled() || this.options.isWindowActive()) return;

    const turnId = typeof event.turn_id === 'string' ? event.turn_id : '';
    if (turnId) {
      const dedupeKey = `${turnKey}\u0000${turnId}\u0000${type}`;
      if (this.sent.has(dedupeKey)) return;
      this.rememberSent(dedupeKey);
    } else {
      const unturnedKey = `${turnKey}\u0000${type}`;
      const previous = this.lastUnturnedAt.get(unturnedKey);
      if (previous !== undefined && timestamp - previous < UNTURNED_DEDUPE_WINDOW_MS) return;
      this.rememberUnturned(unturnedKey, timestamp);
    }

    const title = this.options.sessionTitle(workspace, sessionId)?.trim() || `session ${sessionId.slice(0, 8)}`;
    const durationMs = typeof event.duration_ms === 'number'
      ? event.duration_ms
      : startedAt !== undefined
        ? timestamp - startedAt
        : null;
    const notice = formatSystemNotice({
      title,
      failed: type === 'error',
      stopped: approvalStopped,
      status: type === 'error' ? 'failed' : approvalStopped ? approvalStopStatus(cancelReason) : completionStatus(event),
      durationMs,
      inputTokens: typeof event.input_tokens === 'number' ? event.input_tokens : null,
      outputTokens: typeof event.output_tokens === 'number' ? event.output_tokens : null,
      costUsd: typeof event.cost_usd === 'number' ? event.cost_usd : null,
      output: typeof event.output === 'string' ? event.output : null,
      error: type === 'error' ? (typeof event.message === 'string' ? event.message : null) : cancelDetail,
    });

    try {
      this.options.notify(notice, () => this.options.openSession(workspace, sessionId));
      this.options.log(`shown system notification, sessionId=${sessionId}, type=${type}`);
    } catch (error) {
      const detail = error instanceof Error ? error.message : String(error);
      this.options.log(`system notification failed, sessionId=${sessionId}, type=${type}: ${detail}`);
    }
  }

  private rememberSent(key: string): void {
    this.sent.add(key);
    if (this.sent.size <= MAX_SENT_KEYS) return;
    const oldest = this.sent.values().next().value;
    if (oldest) this.sent.delete(oldest);
  }

  private rememberUnturned(key: string, timestamp: number): void {
    this.lastUnturnedAt.delete(key);
    this.lastUnturnedAt.set(key, timestamp);
    if (this.lastUnturnedAt.size <= MAX_SENT_KEYS) return;
    const oldest = this.lastUnturnedAt.keys().next().value;
    if (oldest) this.lastUnturnedAt.delete(oldest);
  }
}

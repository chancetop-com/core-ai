import type { OcgInboundMessage } from './OcgCli';
import { normalizeWorkspaceKey } from '../engine/EngineSupervisor';

export interface WaitingSession {
  workspace: string;
  sessionId: string;
}

export interface ApprovalNoticesOptions {
  /** The phone message whose sender still waits for this session, or null when nobody does. */
  awaitedMessage: (workspace: string, sessionId: string) => OcgInboundMessage | null;
  /** Resolves to false when the chat service did not take the notice; `current` turns false once it is out of date. */
  send: (message: OcgInboundMessage, current: () => boolean) => Promise<boolean>;
  /** An approval answered sooner than this is not worth a message. */
  delayMs?: number;
  /** Shortest time between two notices to the same session. */
  intervalMs?: number;
}

const DELAY_MS = 5_000;
const INTERVAL_MS = 60_000;

/**
 * Decides when a phone chat hears that its session waits for an approval, which only the desktop can give; from the
 * phone it looks as if the agent hung. One notice covers the whole wait, however many requests queue up in it.
 */
export class ApprovalNotices {
  private waiting: WaitingSession[] = [];
  private readonly timers = new Map<string, ReturnType<typeof setTimeout>>();
  private readonly told = new Set<string>();
  private readonly lastSentAt = new Map<string, number>();

  constructor(private readonly options: ApprovalNoticesOptions) {}

  /** @param waiting every session that waits for an approval now; one that is missing has been answered */
  update(waiting: readonly WaitingSession[]): void {
    this.waiting = [...waiting];
    const keys = new Set(waiting.map(keyOf));
    for (const key of [...this.timers.keys()]) if (!keys.has(key)) this.cancel(key);
    for (const key of [...this.told]) if (!keys.has(key)) this.told.delete(key);
    this.refresh();
  }

  /** Call it when a phone message starts to wait: its session may have been waiting for an approval already. */
  refresh(): void {
    for (const session of this.waiting) {
      const key = keyOf(session);
      if (this.timers.has(key) || this.told.has(key) || !this.options.awaitedMessage(session.workspace, session.sessionId)) continue;
      const earliest = (this.lastSentAt.get(key) ?? -Infinity) + (this.options.intervalMs ?? INTERVAL_MS);
      const delay = Math.max(this.options.delayMs ?? DELAY_MS, earliest - Date.now());
      this.timers.set(key, setTimeout(() => void this.tell(session), delay));
    }
  }

  stop(): void {
    for (const key of [...this.timers.keys()]) this.cancel(key);
    this.told.clear();
    this.lastSentAt.clear();
  }

  private async tell(session: WaitingSession): Promise<void> {
    const key = keyOf(session);
    this.timers.delete(key);
    const message = this.options.awaitedMessage(session.workspace, session.sessionId);
    if (!message) return;
    this.told.add(key);
    this.lastSentAt.set(key, Date.now());
    const current = (): boolean => this.told.has(key) && this.options.awaitedMessage(session.workspace, session.sessionId) !== null;
    if (await this.options.send(message, current) || !this.told.delete(key)) return;
    this.refresh();
  }

  private cancel(key: string): void {
    clearTimeout(this.timers.get(key));
    this.timers.delete(key);
  }
}

function keyOf(session: WaitingSession): string {
  return `${normalizeWorkspaceKey(session.workspace)}\n${session.sessionId}`;
}

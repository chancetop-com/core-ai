import { normalizeWorkspaceKey } from '../engine/EngineSupervisor';

export interface WaitingApproval {
  workspace: string;
  sessionId: string;
  callId: string;
  toolName: string;
}

/**
 * Sessions parked on an approval, in every workspace. The engine announces a request once and gives up on it
 * after a few minutes, so somebody has to remember the ones that are not on screen. Kept here and not in the
 * window, which forgets everything when it reloads.
 */
export class WaitingApprovals {
  private readonly waiting = new Map<string, WaitingApproval>();

  constructor(private readonly onChange: () => void = () => undefined) {}

  list(): WaitingApproval[] {
    return [...this.waiting.values()];
  }

  onEngineEvent(workspace: string, method: string, params: unknown): void {
    if (method !== 'session/event') return;
    const event = (params as { event?: Record<string, unknown> } | null)?.event;
    const sessionId = typeof event?.sessionId === 'string' ? event.sessionId : '';
    if (!event || !sessionId) return;
    const key = keyOf(workspace, sessionId);
    if (event.type === 'tool_approval_request') {
      this.waiting.set(key, { workspace, sessionId, callId: String(event.callId ?? ''), toolName: String(event.toolName ?? 'A tool') });
      this.onChange();
      return;
    }
    const settled = event.type === 'turn_complete' || event.type === 'error'
      || (event.type === 'tool_result' && event.callId === this.waiting.get(key)?.callId)
      || (event.type === 'status_change' && String(event.status ?? '').toLowerCase() !== 'running');
    if (settled) this.drop(key);
  }

  answered(workspace: string, sessionId: string): void {
    this.drop(keyOf(workspace, sessionId));
  }

  /** The turns that asked died with the engine. */
  engineStopped(workspace: string): void {
    const prefix = keyOf(workspace, '');
    for (const key of [...this.waiting.keys()]) if (key.startsWith(prefix)) this.drop(key);
  }

  private drop(key: string): void {
    if (this.waiting.delete(key)) this.onChange();
  }
}

function keyOf(workspace: string, sessionId: string): string {
  return `${normalizeWorkspaceKey(workspace)}\u0000${sessionId}`;
}

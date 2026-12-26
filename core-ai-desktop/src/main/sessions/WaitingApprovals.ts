import { normalizeWorkspaceKey } from '../engine/EngineSupervisor';

export interface WaitingApproval {
  id: number;
  workspace: string;
  sessionId: string;
  callId: string;
  toolName: string;
  arguments: string | null;
  suggestedPattern: string | null;
  /** The subagent that asks; null for the session's own agent. */
  taskId: string | null;
  taskName: string | null;
}

interface StartedCall {
  callId: string;
  taskId: string | null;
  parentCallId: string | null;
  description: string | null;
}

/**
 * Tool calls waiting for the user, oldest first, in every workspace. Subagents ask from their own threads, so a
 * session can wait on several calls at once and on calls that outlive its turn. The engine announces a request
 * once and gives up on it after a few minutes, so somebody has to remember the ones that are not on screen. Kept
 * here and not in the window, which forgets everything when it reloads.
 *
 * Engine 2.0.115 to 2.0.117 let subagents ask but neither name them in the request nor announce that a request is
 * over. The call that was started tells who asks, and the end of that agent ends its requests.
 */
export class WaitingApprovals {
  private waiting: WaitingApproval[] = [];
  /** Newest first, by session. */
  private readonly started = new Map<string, StartedCall[]>();
  private lastId = 0;

  constructor(private readonly onChange: () => void = () => undefined) {}

  list(): WaitingApproval[] {
    return [...this.waiting];
  }

  onEngineEvent(workspace: string, method: string, params: unknown): void {
    if (method !== 'session/event') return;
    const event = (params as { event?: Record<string, unknown> } | null)?.event;
    const sessionId = textOrNull(event?.sessionId);
    if (!event || !sessionId) return;
    const taskId = textOrNull(event.taskId);
    const callId = String(event.callId ?? '');
    const session = keyOf(workspace, sessionId);
    const calls = this.started.get(session) ?? [];
    switch (event.type) {
      case 'tool_start':
        this.started.set(session, [{ callId, taskId, parentCallId: textOrNull(event.parentCallId), description: descriptionOf(event) }, ...calls]);
        break;
      case 'tool_approval_request': {
        const asker = taskId ? { taskId, taskName: textOrNull(event.taskName) } : askerOf(calls, callId);
        this.waiting.push({
          id: ++this.lastId,
          workspace,
          sessionId,
          callId,
          toolName: String(event.toolName ?? 'A tool'),
          arguments: textOrNull(event.arguments),
          suggestedPattern: textOrNull(event.suggestedPattern),
          ...asker,
        });
        this.onChange();
        break;
      }
      // Two subagents can use the same call id, so an answer belongs to the call and its agent.
      case 'tool_approval_resolved':
        this.drop(workspace, sessionId, (approval) => approval.callId === callId && approval.taskId === taskId);
        break;
      case 'tool_result': {
        const asker = taskId ?? askerOf(calls, callId).taskId;
        this.drop(workspace, sessionId, (approval) => approval.callId === callId && approval.taskId === asker);
        if (event.status === 'async_launched') break;
        // A foreground subagent is over when the call that started it is.
        const inside = calls.filter((call) => call.parentCallId === callId);
        this.drop(workspace, sessionId, (approval) => approval.taskId !== null
          && inside.some((call) => call.callId === approval.callId && (call.taskId ?? callId) === approval.taskId));
        this.started.set(session, calls.filter((call) => call.callId !== callId && call.parentCallId !== callId));
        break;
      }
      case 'task_status':
        this.drop(workspace, sessionId, (approval) => approval.taskId !== null && approval.taskId === taskId);
        break;
      // The session's own agent cannot wait any longer than its turn. A subagent can.
      case 'turn_complete':
      case 'error':
        this.drop(workspace, sessionId, (approval) => approval.taskId === null);
        break;
      case 'status_change':
        if (String(event.status ?? '').toLowerCase() !== 'running') this.drop(workspace, sessionId, (approval) => approval.taskId === null);
        break;
      default:
        break;
    }
  }

  /**
   * Call it before sending an answer and the result once the engine has taken it. By then the next subagent may
   * already wait under the same call id, and that request is not the one the user answered.
   */
  answering(workspace: string, sessionId: string, callId: string): () => void {
    const answered = this.waiting.find((approval) => approval.callId === callId
      && keyOf(approval.workspace, approval.sessionId) === keyOf(workspace, sessionId));
    return () => this.drop(workspace, sessionId, (approval) => approval === answered);
  }

  sessionDeleted(workspace: string, sessionId: string): void {
    this.started.delete(keyOf(workspace, sessionId));
    this.drop(workspace, sessionId, () => true);
  }

  /** The agents that asked died with the engine. */
  engineStopped(workspace: string): void {
    for (const session of [...this.started.keys()]) if (session.startsWith(keyOf(workspace, ''))) this.started.delete(session);
    this.drop(workspace, null, () => true);
  }

  private drop(workspace: string, sessionId: string | null, matches: (approval: WaitingApproval) => boolean): void {
    const scope = keyOf(workspace, sessionId ?? '');
    const kept = this.waiting.filter((approval) => {
      const session = keyOf(approval.workspace, approval.sessionId);
      return !((sessionId === null ? session.startsWith(scope) : session === scope) && matches(approval));
    });
    if (kept.length === this.waiting.length) return;
    this.waiting = kept;
    this.onChange();
  }
}

function keyOf(workspace: string, sessionId: string): string {
  return `${normalizeWorkspaceKey(workspace)}\u0000${sessionId}`;
}

function askerOf(calls: StartedCall[], callId: string): { taskId: string | null; taskName: string | null } {
  const call = calls.find((started) => started.callId === callId);
  if (!call?.parentCallId) return { taskId: null, taskName: null };
  return {
    taskId: call.taskId ?? call.parentCallId,
    taskName: calls.find((started) => started.callId === call.parentCallId)?.description ?? null,
  };
}

/** What a `task` call says the subagent is for. */
function descriptionOf(event: Record<string, unknown>): string | null {
  if (event.toolName !== 'task') return null;
  try {
    return textOrNull((JSON.parse(String(event.arguments)) as { description?: unknown }).description);
  } catch {
    return null;
  }
}

function textOrNull(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value : null;
}

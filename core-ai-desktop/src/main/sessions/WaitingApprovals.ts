import { normalizeWorkspaceKey } from '../engine/EngineSupervisor';

export interface WaitingApproval {
  id: number;
  workspace: string;
  workspaceKey: string;
  sessionId: string;
  callId: string;
  approvalId: string | null;
  toolName: string;
  arguments: string | null;
  suggestedPattern: string | null;
  /** The subagent that asks; null for the session's own agent. */
  taskId: string | null;
  taskName: string | null;
}

export interface OpenStateApproval {
  callId?: unknown;
  approval_id?: unknown;
  approvalId?: unknown;
  toolName?: unknown;
  arguments?: unknown;
  suggestedPattern?: unknown;
  taskId?: unknown;
  taskName?: unknown;
}

interface StartedCall {
  callId: string;
  taskId: string | null;
  parentCallId: string | null;
  description: string | null;
}

interface SettledEntry {
  rev: number;
  scope: string;
  callId: string | null;
  taskId: string | null;
  /** True when the entire session/workspace was cleared (turn_complete, delete, engineStopped). */
  allForScope: boolean;
  mainOnly: boolean;
}

const MAX_SETTLED_HISTORY = 200;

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
  private readonly settled: SettledEntry[] = [];
  private lastId = 0;
  private rev = 0;

  constructor(private readonly onChange: () => void = () => undefined) {}

  list(): WaitingApproval[] {
    return [...this.waiting];
  }

  revision(): number {
    return this.rev;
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
        const approvalId = textOrNull(event.approval_id) ?? textOrNull(event.approvalId);
        const existing = this.waiting.find((approval) =>
          keyOf(approval.workspace, approval.sessionId) === session
          && approval.callId === callId
          && approval.taskId === asker.taskId
          && (approvalId === null || approval.approvalId === null || approval.approvalId === approvalId));
        if (existing) {
          if (existing.approvalId === null && approvalId !== null) existing.approvalId = approvalId;
          if (existing.taskName === null && asker.taskName !== null) existing.taskName = asker.taskName;
          break;
        }
        this.rev += 1;
        this.waiting.push({
          id: ++this.lastId,
          workspace,
          workspaceKey: normalizeWorkspaceKey(workspace),
          sessionId,
          callId,
          approvalId,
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
        this.recordSettled({ scope: session, callId, taskId, allForScope: false, mainOnly: false });
        this.drop(workspace, sessionId, (approval) => approval.callId === callId && approval.taskId === taskId);
        break;
      case 'tool_result': {
        const asker = taskId ?? askerOf(calls, callId).taskId;
        this.recordSettled({ scope: session, callId, taskId: asker, allForScope: false, mainOnly: false });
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
        this.recordSettled({ scope: session, callId: null, taskId, allForScope: false, mainOnly: false });
        this.drop(workspace, sessionId, (approval) => approval.taskId !== null && approval.taskId === taskId);
        break;
      // The session's own agent cannot wait any longer than its turn. A subagent can.
      case 'turn_complete':
      case 'error':
        this.recordSettled({ scope: session, callId: null, taskId: null, allForScope: true, mainOnly: true });
        this.drop(workspace, sessionId, (approval) => approval.taskId === null);
        break;
      case 'status_change':
        if (String(event.status ?? '').toLowerCase() !== 'running') {
          this.recordSettled({ scope: session, callId: null, taskId: null, allForScope: true, mainOnly: true });
          this.drop(workspace, sessionId, (approval) => approval.taskId === null);
        }
        break;
      default:
        break;
    }
  }

  /**
   * Reconciles a session's snapshot from `session/resume` against live events that may have
   * arrived since `sinceRevision`. Existing entries keep their id (so button arming is not reset),
   * requests settled after `sinceRevision` are never resurrected, and live requests already in
   * `waiting` are preserved.
   */
  syncFromOpenState(
    workspace: string,
    sessionId: string,
    pending: readonly OpenStateApproval[] | null | undefined,
    sinceRevision: number,
  ): void {
    if (!Array.isArray(pending) || pending.length === 0) return;
    const scope = keyOf(workspace, sessionId);
    const workspaceKey = normalizeWorkspaceKey(workspace);
    const existingForScope = this.waiting.filter((approval) => keyOf(approval.workspace, approval.sessionId) === scope);
    const matched = new Set<WaitingApproval>();
    const mergedForScope: WaitingApproval[] = [];
    let added = false;
    for (const raw of pending) {
      const callId = textOrNull(raw?.callId);
      if (!callId) continue;
      const taskId = textOrNull(raw?.taskId);
      if (this.wasSettledSince(scope, callId, taskId, sinceRevision)) continue;
      const approvalId = textOrNull(raw?.approval_id) ?? textOrNull(raw?.approvalId);
      const existing = existingForScope.find((approval) =>
        !matched.has(approval)
        && approval.callId === callId
        && approval.taskId === taskId
        && (approvalId === null || approval.approvalId === null || approval.approvalId === approvalId));
      if (existing) {
        if (existing.approvalId === null && approvalId !== null) existing.approvalId = approvalId;
        matched.add(existing);
        mergedForScope.push(existing);
        continue;
      }
      this.rev += 1;
      mergedForScope.push({
        id: ++this.lastId,
        workspace,
        workspaceKey,
        sessionId,
        callId,
        approvalId,
        toolName: textOrNull(raw?.toolName) ?? 'A tool',
        arguments: textOrNull(raw?.arguments),
        suggestedPattern: textOrNull(raw?.suggestedPattern),
        taskId,
        taskName: textOrNull(raw?.taskName),
      });
      added = true;
    }
    if (!added) return;
    // Live requests that arrived after the snapshot are newer, so keep them after snapshot entries.
    for (const existing of existingForScope) {
      if (!matched.has(existing)) mergedForScope.push(existing);
    }
    const firstScopeIdx = this.waiting.findIndex((approval) => keyOf(approval.workspace, approval.sessionId) === scope);
    const others = this.waiting.filter((approval) => keyOf(approval.workspace, approval.sessionId) !== scope);
    if (firstScopeIdx < 0) {
      this.waiting = [...others, ...mergedForScope];
    } else {
      const beforeCount = this.waiting.slice(0, firstScopeIdx)
        .filter((approval) => keyOf(approval.workspace, approval.sessionId) !== scope).length;
      this.waiting = [...others.slice(0, beforeCount), ...mergedForScope, ...others.slice(beforeCount)];
    }
    this.onChange();
  }

  /**
   * Call it before sending an answer and the result once the engine has taken it. By then the next subagent may
   * already wait under the same call id, and that request is not the one the user answered.
   */
  answering(workspace: string, sessionId: string, callId: string, approvalId?: string | null): () => void {
    const scope = keyOf(workspace, sessionId);
    const targetApprovalId = textOrNull(approvalId);
    const answered = this.waiting.find((approval) =>
      keyOf(approval.workspace, approval.sessionId) === scope
      && (targetApprovalId && approval.approvalId
        ? approval.approvalId === targetApprovalId
        : approval.callId === callId));
    return () => {
      this.recordSettled({ scope, callId, taskId: answered?.taskId ?? null, allForScope: false, mainOnly: false });
      this.drop(workspace, sessionId, (approval) => approval === answered);
    };
  }

  sessionDeleted(workspace: string, sessionId: string): void {
    const scope = keyOf(workspace, sessionId);
    this.started.delete(scope);
    this.recordSettled({ scope, callId: null, taskId: null, allForScope: true, mainOnly: false });
    this.drop(workspace, sessionId, () => true);
  }

  /** The agents that asked died with the engine. */
  engineStopped(workspace: string): void {
    const prefix = keyOf(workspace, '');
    for (const session of [...this.started.keys()]) if (session.startsWith(prefix)) this.started.delete(session);
    this.recordSettled({ scope: prefix, callId: null, taskId: null, allForScope: true, mainOnly: false });
    this.drop(workspace, null, () => true);
  }

  private recordSettled(entry: Omit<SettledEntry, 'rev'>): void {
    this.rev += 1;
    this.settled.push({ ...entry, rev: this.rev });
    if (this.settled.length > MAX_SETTLED_HISTORY) {
      this.settled.splice(0, this.settled.length - MAX_SETTLED_HISTORY);
    }
  }

  private wasSettledSince(scope: string, callId: string, taskId: string | null, sinceRevision: number): boolean {
    for (let i = this.settled.length - 1; i >= 0; i -= 1) {
      const entry = this.settled[i];
      if (entry.rev <= sinceRevision) break;
      const scopeMatches = entry.scope.endsWith('\u0000')
        ? scope.startsWith(entry.scope)
        : entry.scope === scope;
      if (!scopeMatches) continue;
      if (entry.allForScope) {
        if (!entry.mainOnly || taskId === null) return true;
        continue;
      }
      if (entry.callId === null && entry.taskId !== null && entry.taskId === taskId) return true;
      if (entry.callId === callId && entry.taskId === taskId) return true;
    }
    return false;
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

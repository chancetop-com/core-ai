import type { HistoryMessage } from '../../api/session';
import type { ChatMessage, ToolEvent } from './types';

// Stream-recovery invariants for the chat message list:
// - only a turn-begin marker (STATUS_CHANGE running) may clear the active bubble,
//   which makes server-side event replay idempotent after an SSE reconnect;
// - a history re-sync may never delete locally streamed content the persisted
//   history does not have yet (the agent reply is only persisted at turn end).

/**
 * Reset the trailing agent bubble so replayed turn events rebuild it from scratch.
 * Mirrors the server buffer semantics: SessionChannelService clears its event buffer
 * when a RUNNING status event arrives, so replay always starts from the turn begin.
 */
export function clearActiveAgentBubble(messages: ChatMessage[]): ChatMessage[] {
  const last = messages[messages.length - 1];
  if (!last || last.role !== 'agent' || last.segments.length === 0) return messages;
  const updated = [...messages];
  updated[updated.length - 1] = { ...last, segments: [] };
  return updated;
}

function toolStillRunning(tool: ToolEvent): boolean {
  return tool.type === 'start' || (tool.children?.some(toolStillRunning) ?? false);
}

export function hasUnfinishedTools(message: ChatMessage): boolean {
  return message.segments.some(segment => segment.type === 'tools' && segment.tools.some(toolStillRunning));
}

export function needsReplySync(messages: ChatMessage[]): boolean {
  const last = messages.at(-1);
  if (!last || last.sendFailed) return false;
  return last.role === 'user' || (last.seq === undefined && !last.completed);
}

export interface ReplyCursor {
  afterSeq: number;
  expectedUsers: number;
  previousReplies: number;
}

export function replyCursor(messages: ChatMessage[], sending: boolean): ReplyCursor {
  return {
    afterSeq: messages.findLast(m => m.seq !== undefined)?.seq ?? 0,
    expectedUsers: messages.filter(m => m.role === 'user' && !m.sendFailed).length + (sending ? 1 : 0),
    previousReplies: messages.filter(m => m.role === 'agent' && (m.seq !== undefined || m.completed) && !m.sendFailed).length,
  };
}

export function hasReplySince(history: HistoryMessage[], cursor: ReplyCursor): boolean {
  const last = history.at(-1);
  if (!last || last.role === 'user' || (last.seq ?? history.length) <= cursor.afterSeq) return false;
  const users = history.filter(m => m.role === 'user').length;
  return users >= cursor.expectedUsers && history.length - users > cursor.previousReplies;
}

export interface StrandedTurnState {
  /** Consecutive polls where the backend said running with no stream left to hear it on. */
  strandedPolls: number;
  /** Stop believing the status and rebuild the session from history. */
  recover: boolean;
}

/**
 * Decide whether a "running" answer from the backend is still worth waiting on.
 *
 * Once the stream is gone and the capped re-attach has given up, this client can never
 * observe the turn again: it would sit on "running" — composer locked, spinner up — for
 * as long as the backend keeps saying so, with no path back to idle. That is not a
 * hypothetical; a turn whose state is never cleared server-side reports running forever.
 * Requiring two consecutive stranded polls keeps a re-attach that is still in flight
 * from being cut short.
 */
export function trackStrandedTurn(input: {
  hasLiveStream: boolean;
  reconnectsExhausted: boolean;
  strandedPolls: number;
  maxStrandedPolls: number;
}): StrandedTurnState {
  if (input.hasLiveStream || !input.reconnectsExhausted) return { strandedPolls: 0, recover: false };
  const strandedPolls = input.strandedPolls + 1;
  return { strandedPolls, recover: strandedPolls >= input.maxStrandedPolls };
}

export function ensureTrailingAgentBubble(messages: ChatMessage[]): ChatMessage[] {
  const last = messages[messages.length - 1];
  if (last?.role === 'agent' && last.seq === undefined && !last.completed) return messages;
  return [...messages, { role: 'agent', segments: [], timestamp: new Date().toISOString() }];
}

// Transcript records in, trajectory out: turns, the model steps inside them, and the tool calls each
// step made, with the time every one of them took. Pure and rebuilt from scratch on each change.
//
// The record log has no marker for a model call, so steps and model time are inferred from what
// surrounds them; everything else is read straight from the records.
import { parseArguments, parseScheduledTaskPrompt, parseTaskNotifications, systemReminderText } from '../transcript/classify';
import { recordBool, recordNumber, recordText, type TranscriptRecord, type TurnInput } from '../transcript/records';
import { launchesTask, openCallOutcome, toolOutcome, type TraceStatus } from './traceOutcome';

/** Epoch milliseconds; `end` is null while the activity is still going. */
export interface TraceSpan {
  start: number;
  end: number | null;
}

export interface TraceNote {
  type: 'note';
  id: string;
  kind: 'user' | 'context' | 'error';
  label: string;
  text: string;
  record: TranscriptRecord | null;
  /** Position inside turn_start.inputs, which is how the engine addresses a large input's payload. */
  inputIndex: number | null;
  span: TraceSpan | null;
}

export interface TraceCall {
  type: 'call';
  id: string;
  callId: string;
  name: string;
  parentCallId: string | null;
  /** Its parent exists but was not loaded, or belongs to a turn that was. */
  orphan: boolean;
  children: TraceCall[];
  start: TranscriptRecord | null;
  result: TranscriptRecord | null;
  status: TraceStatus;
  note: string | null;
  decision: string | null;
  /** Execution only; time spent waiting for the user is in `wait`. */
  span: TraceSpan | null;
  wait: TraceSpan | null;
  durationMs: number | null;
  /** Terminal state of the background task this call launched. */
  taskStatus: string | null;
}

export interface TraceStep {
  type: 'step';
  id: string;
  text: TranscriptRecord[];
  reasoning: TranscriptRecord[];
  calls: TraceCall[];
  span: TraceSpan | null;
  /** Later replies that only called tools: real model time, but no text to give them a row. */
  silentSpans: TraceSpan[];
}

export type TraceEntry = TraceNote | TraceStep;

export interface TraceUsage {
  input: number;
  output: number;
  cached: number;
  cost: number;
}

export interface TraceTurn {
  id: string;
  /** The entry that opened the turn; it stays visible when the turn is folded. */
  head: TraceNote;
  entries: TraceEntry[];
  status: 'running' | 'done' | 'cancelled' | 'failed';
  span: TraceSpan | null;
  durationMs: number | null;
  firstTokenMs: number | null;
  usage: TraceUsage | null;
  model: string | null;
  thinkingLevel: string | null;
  /** Copied from the session this one was forked from; not part of this session's own totals. */
  inherited: boolean;
  /** Rebuilt from saved context: the order is right, the timestamps mean nothing. */
  untimed: boolean;
}

export interface TraceModel {
  turns: TraceTurn[];
  stats: TraceStats;
}

export interface TraceStats {
  turns: number;
  /** Model round trips, estimated: the log has no record of one that left neither text nor a pause. */
  replies: number;
  calls: number;
  failed: number;
  usage: TraceUsage;
}

/** A silent gap this long between a result and the next call is a model round trip, not hook overhead. */
export const SILENT_STEP_MS = 300;

interface Draft {
  turn: TraceTurn;
  step: TraceStep | null;
  /** When the last thing the model could have been waiting for ended. */
  idleSince: number | null;
  lastTs: number | null;
  ended: boolean;
  compression: TraceNote | null;
}

interface CallIndex {
  byId: Map<string, TraceCall>;
  batchOf: Map<string, string[]>;
  requestedAt: Map<string, number>;
  decided: Map<string, { decision: string; ts: number }>;
  tasks: Map<string, string>;
  turnOf: Map<TraceCall, Draft>;
}

export function buildTrace(records: TranscriptRecord[], running: boolean): TraceModel {
  const drafts: Draft[] = [];
  const byTurn = new Map<string, Draft>();
  const index = indexCalls(records);
  for (const record of records) {
    const draft = draftFor(record, drafts, byTurn);
    if (draft) apply(draft, record, index);
  }
  drafts.forEach((draft, position) => finish(draft, running && position === drafts.length - 1));
  for (const [call, draft] of index.turnOf) settleCall(call, draft, index);
  const turns = drafts.map((draft) => draft.turn);
  return { turns, stats: statsOf(turns, index) };
}

/** Approvals, batches and background tasks are joined by id: their records can land out of order. */
function indexCalls(records: TranscriptRecord[]): CallIndex {
  const index: CallIndex = {
    byId: new Map(), batchOf: new Map(), requestedAt: new Map(), decided: new Map(), tasks: new Map(), turnOf: new Map(),
  };
  for (const record of records) {
    if (record.kind === 'batch_tool_start' && Array.isArray(record.tools)) {
      const ids = record.tools
        .map((tool) => (tool as Record<string, unknown> | null)?.call_id)
        .filter((id): id is string => typeof id === 'string');
      for (const id of ids) index.batchOf.set(id, ids);
    } else if (record.kind === 'tool_approval' && typeof record.callId === 'string') {
      if (typeof record.decision === 'string') index.decided.set(record.callId, { decision: record.decision, ts: record.ts ?? 0 });
      else index.requestedAt.set(record.callId, record.ts ?? 0);
    } else if (record.kind === 'task_status' && typeof record.taskId === 'string') {
      index.tasks.set(record.taskId, String(record.status ?? ''));
    }
  }
  return index;
}

function draftFor(record: TranscriptRecord, drafts: Draft[], byTurn: Map<string, Draft>): Draft | null {
  const turnId = typeof record.turn_id === 'string' && record.turn_id ? record.turn_id : null;
  const known = turnId ? byTurn.get(turnId) : undefined;
  if (known) return known;
  // Session-level records (a manual compaction, a queue error) belong after whatever came before.
  if (!turnId && record.kind !== 'turn_start') return drafts[drafts.length - 1] ?? null;
  const id = turnId ?? `t${record.seq}`;
  const untimed = record.synthetic === true || record.seq < 0;
  const draft: Draft = {
    turn: {
      id,
      head: note(record, 'context', 'Context', 'The start of this turn is not loaded yet', { recordless: true }),
      entries: [],
      status: 'done',
      span: null,
      durationMs: null,
      firstTokenMs: null,
      usage: null,
      model: null,
      thinkingLevel: null,
      inherited: record.inherited === true,
      untimed,
    },
    step: null,
    idleSince: null,
    lastTs: null,
    ended: false,
    compression: null,
  };
  drafts.push(draft);
  byTurn.set(id, draft);
  return draft;
}

function apply(draft: Draft, record: TranscriptRecord, index: CallIndex): void {
  const { turn } = draft;
  const ts = timeOf(record);
  // A turn the engine lost to a crash is only closed when the session is next opened, possibly days
  // later; that closing record carries no duration and must not stretch the turn. Nor may the memory
  // and task records that keep arriving after a turn has ended.
  const lateClose = record.kind === 'turn_complete' && recordNumber(record, 'duration_ms') === undefined;
  if (ts !== null && !draft.ended && record.kind !== 'task_status' && !lateClose) draft.lastTs = Math.max(draft.lastTs ?? ts, ts);
  switch (record.kind) {
    case 'turn_start':
      openTurn(draft, record);
      return;
    case 'assistant_text':
    case 'reasoning':
      addReply(draft, record);
      return;
    case 'tool_start':
    case 'tool_result':
      addCall(draft, record, index);
      return;
    case 'steer':
      if (record.state === 'pending') turn.entries.push(note(record, 'user', 'Steer', recordText(record, 'text') ?? ''));
      // The message enters the context right before the next model call, so whatever follows is a new step.
      else if (record.state === 'committed') {
        draft.step = null;
        draft.idleSince = ts ?? draft.idleSince;
      } else if (record.state === 'cancelled') {
        const pending = recordNumber(record, 'ref_seq');
        turn.entries = turn.entries.filter((entry) => !(entry.type === 'note' && entry.record?.kind === 'steer' && entry.record.seq === pending));
      }
      return;
    case 'compression':
      addCompression(draft, record);
      return;
    case 'notice':
      turn.entries.push(note(record, record.level === 'error' ? 'error' : 'context', 'Notice',
        systemReminderText(recordText(record, 'text')) ?? recordText(record, 'text') ?? ''));
      return;
    case 'sandbox':
      turn.entries.push(note(record, 'context', 'Sandbox', recordText(record, 'message') ?? String(record.type ?? '')));
      return;
    case 'custom':
      if (record.name === 'memory') addMemory(draft, record);
      else if (record.name === 'skill_sdk_call') addScriptCall(draft, record, index);
      return;
    case 'error':
      turn.entries.push(note(record, 'error', 'Error', recordText(record, 'message') ?? 'Unknown error'));
      if (record.terminal === true) closeTurn(draft, record, 'failed');
      return;
    case 'turn_complete':
      addFallbackOutput(draft, record);
      closeTurn(draft, record, record.cancelled === true ? 'cancelled' : 'done');
      return;
    default:
  }
}

function openTurn(draft: Draft, record: TranscriptRecord): void {
  const { turn } = draft;
  const inputs = Array.isArray(record.inputs) ? record.inputs as TurnInput[] : [];
  const notes = inputs.map((input, index) => inputNote(record, input, index));
  turn.head = notes.shift() ?? note(record, 'context', 'Context', '');
  turn.entries.push(...notes);
  turn.model = typeof record.model === 'string' ? record.model : null;
  turn.thinkingLevel = typeof record.thinking_level === 'string' ? record.thinking_level : null;
  const ts = timeOf(record);
  if (ts !== null) turn.span = { start: ts, end: null };
  draft.idleSince = ts;
}

function inputNote(record: TranscriptRecord, input: TurnInput, inputIndex: number): TraceNote {
  const text = input.text ?? input.text_preview ?? '';
  const options = { inputIndex };
  const reminder = systemReminderText(text);
  if (reminder) return note(record, 'context', 'System reminder', reminder, options);
  const tasks = parseTaskNotifications(text);
  if (tasks) {
    const summary = tasks.map((task) => `${task.label ?? 'Background task'} ${task.status}: ${task.detail}`).join('\n');
    return note(record, 'context', 'Background task', summary, options);
  }
  const scheduled = parseScheduledTaskPrompt(text);
  if (scheduled) return note(record, 'context', 'Scheduled task', `${scheduled.name}${scheduled.input ? `: ${scheduled.input}` : ''}`, options);
  const source = typeof record.source === 'string' ? record.source : 'user';
  if (source !== 'user') return note(record, 'context', source === 'agent_event' ? 'Agent event' : 'Background task', text, options);
  const names = (input.attachments ?? []).map((attachment) => attachment.filename ?? 'attachment');
  return note(record, 'user', 'User', text || names.join(', '), options);
}

/**
 * One model reply is written as text, then reasoning, then its tool calls (the engine flushes the
 * buffered text when reasoning completes); projected history writes reasoning first. Either way a
 * part that the current step already has, or any part after its calls began, opens the next step.
 */
function addReply(draft: Draft, record: TranscriptRecord): void {
  const isText = record.kind === 'assistant_text';
  if (!recordText(record, isText ? 'text' : 'reasoning')) return;
  draft.compression = null;
  let step = draft.step;
  const complete = step !== null && step.text.length > 0 && step.reasoning.length > 0;
  // A background subagent's call can land in the middle of a reply and does not end it.
  const called = step !== null && step.calls.some((call) => !call.orphan);
  if (!step || called || complete || (!isText && step.reasoning.length > 0)) step = openStep(draft, record);
  (isText ? step.text : step.reasoning).push(record);
  const ts = timeOf(record);
  if (ts !== null) {
    if (step.span) step.span.end = Math.max(step.span.end ?? ts, ts);
    draft.idleSince = ts;
  }
}

function openStep(draft: Draft, record: TranscriptRecord): TraceStep {
  const ts = timeOf(record);
  const step: TraceStep = {
    type: 'step',
    id: `s:${record.seq}`,
    text: [],
    reasoning: [],
    calls: [],
    span: ts === null ? null : { start: Math.min(draft.idleSince ?? ts, ts), end: ts },
    silentSpans: [],
  };
  draft.step = step;
  draft.turn.entries.push(step);
  return step;
}

function addCall(draft: Draft, record: TranscriptRecord, index: CallIndex): void {
  const callId = String(record.callId ?? '');
  const existing = index.byId.get(callId);
  const parentCallId = typeof record.parentCallId === 'string' && record.parentCallId ? record.parentCallId : null;
  const ts = timeOf(record);
  if (record.kind === 'tool_result' && existing) {
    existing.result = record;
    if (!existing.parentCallId && ts !== null) draft.idleSince = Math.max(draft.idleSince ?? ts, ts);
    return;
  }
  const call: TraceCall = {
    type: 'call',
    id: `c:${record.seq}`,
    callId,
    name: String(record.toolName ?? 'tool'),
    parentCallId,
    orphan: false,
    children: [],
    start: record.kind === 'tool_start' ? record : null,
    result: record.kind === 'tool_result' ? record : null,
    status: 'unknown',
    note: null,
    decision: null,
    span: null,
    wait: null,
    durationMs: null,
    taskStatus: null,
  };
  if (callId) index.byId.set(callId, call);
  index.turnOf.set(call, draft);
  const parent = parentCallId ? index.byId.get(parentCallId) : undefined;
  if (parent && index.turnOf.get(parent) === draft) {
    parent.children.push(call);
    return;
  }
  // A background subagent keeps working after its turn ended; its calls are stamped with whichever
  // turn is open, so they are shown there, marked as belonging to something else.
  call.orphan = parentCallId !== null;
  if (!call.orphan) draft.compression = null;
  let step = draft.step;
  if (!step) step = openStep(draft, record);
  else if (!call.orphan && ts !== null && draft.idleSince !== null && ts - draft.idleSince >= SILENT_STEP_MS) {
    // While a sibling is still open the wait is for the user or the batch, not for the model.
    const own = step.calls.filter((other) => !other.orphan);
    if (own.length > 0 && own.every((other) => other.result !== null)) step.silentSpans.push({ start: draft.idleSince, end: ts });
  }
  step.calls.push(call);
  if (!call.orphan && ts !== null) draft.idleSince = Math.max(draft.idleSince ?? ts, ts);
}

function settleCall(call: TraceCall, draft: Draft, index: CallIndex): void {
  const requested = index.requestedAt.get(call.callId);
  const decided = index.decided.get(call.callId);
  const turnRunning = draft.turn.status === 'running';
  call.decision = decided?.decision ?? null;
  const outcome = call.result
    ? toolOutcome(call.name, String(call.result.status ?? 'unknown'), recordText(call.result, 'result'))
    : outlivesTurn(call, draft, index)
      ? { status: 'unknown' as const, note: 'result not recorded' }
      : openCallOutcome(turnRunning, call.decision, requested !== undefined && !decided);
  call.status = outcome.status;
  call.note = outcome.note;
  const taskId = call.result?.taskId ?? call.start?.taskId;
  if (typeof taskId === 'string' && launchesTask(call.name)) call.taskStatus = index.tasks.get(taskId) ?? null;
  const measured = call.result ? recordNumber(call.result, 'durationMs') : undefined;
  if (draft.turn.untimed) return;
  const startedAt = call.start ? timeOf(call.start) : null;
  const endedAt = call.result ? timeOf(call.result) : null;
  if (requested) call.wait = { start: requested, end: decided?.ts || endedAt || (turnRunning ? null : draft.lastTs) };
  if (endedAt === null) {
    if (startedAt !== null && !(call.wait && call.wait.end === null)) {
      const start = decided?.ts || startedAt;
      call.span = { start, end: turnRunning ? null : Math.max(start, draft.lastTs ?? start) };
    }
    return;
  }
  call.durationMs = measured ?? (startedAt === null ? null : Math.max(0, endedAt - startedAt));
  if (measured === undefined) {
    call.span = { start: startedAt ?? endedAt, end: endedAt };
    return;
  }
  // Results of a parallel batch are all written once its slowest call finishes, so a member's bar
  // starts where the batch started executing; a lone call is measured back from its result.
  const batch = index.batchOf.get(call.callId);
  const begun = batch ? batchStart(batch, index) : null;
  const start = begun ?? Math.max(startedAt ?? 0, endedAt - measured);
  call.span = { start, end: Math.min(endedAt, start + measured) };
}

/**
 * A background subagent works on after its turn, but nothing is recorded while no turn is open: the
 * end of such a call is unknown, which is not the same as cut off.
 */
function outlivesTurn(call: TraceCall, draft: Draft, index: CallIndex): boolean {
  if (draft.turn.status === 'running' || draft.turn.status === 'cancelled') return false;
  if (call.orphan) return true;
  let parent = call.parentCallId ? index.byId.get(call.parentCallId) : undefined;
  for (let depth = 0; parent && depth < 16; depth += 1) {
    if (parent.result?.status === 'async_launched') return true;
    parent = parent.parentCallId ? index.byId.get(parent.parentCallId) : undefined;
  }
  return false;
}

function batchStart(batch: string[], index: CallIndex): number | null {
  let latest: number | null = null;
  for (const callId of batch) {
    const start = index.byId.get(callId)?.start;
    const ts = Math.max(start ? timeOf(start) ?? 0 : 0, index.decided.get(callId)?.ts ?? 0);
    if (ts > 0) latest = Math.max(latest ?? ts, ts);
  }
  return latest;
}

function addCompression(draft: Draft, record: TranscriptRecord): void {
  const ts = timeOf(record);
  if (recordBool(record, 'completed') !== true) {
    // Compression runs right before a model call, so one that was given up on is over (and leaves no
    // record of it) as soon as the main agent does anything else.
    draft.compression = note(record, 'context', 'Compression', 'Compressing the context…');
    return;
  }
  const count = (field: string): string => (recordNumber(record, field) ?? 0).toLocaleString('en-US');
  const tokens = recordNumber(record, 'context_tokens') !== undefined && recordNumber(record, 'after_context_tokens') !== undefined
    ? ` · ${count('context_tokens')} → ${count('after_context_tokens')} tokens` : '';
  const done = note(record, 'context', 'Compression',
    `Context compressed: ${count('before_count')} → ${count('after_count')} messages${tokens}`);
  const startedAt = draft.compression?.span?.start;
  if (startedAt !== undefined && ts !== null) done.span = { start: startedAt, end: ts };
  draft.compression = null;
  draft.turn.entries.push(done);
  draft.step = null;
  if (ts !== null) draft.idleSince = Math.max(draft.idleSince ?? ts, ts);
}

/** Of the custom events, only memory updates and script calls are steps; the rest drive UI. */
function addMemory(draft: Draft, record: TranscriptRecord): void {
  const data = parseArguments(recordText(record, 'data')) ?? {};
  const files = [data.added, data.updated].flatMap((list) => Array.isArray(list) ? list.map(String) : []);
  if (String(data.phase ?? '').toUpperCase() !== 'COMPLETED' || !files.length) return;
  draft.turn.entries.push(note(record, 'context', 'Memory', `Memory updated: ${files.join(', ')}`));
}

/**
 * A script that calls tools through the skill SDK bypasses the usual tool records and leaves one event
 * per finished call. The event does not name its caller, which can only be the shell command running.
 */
function addScriptCall(draft: Draft, record: TranscriptRecord, index: CallIndex): void {
  const data = parseArguments(recordText(record, 'data'));
  if (!data) return;
  const shell = [...index.turnOf].reverse()
    .find(([call, owner]) => owner === draft && call.name === 'run_bash_command' && call.result === null)?.[0];
  addCall(draft, {
    ...record,
    kind: 'tool_result',
    callId: String(data.call_id ?? `sdk-${record.seq}`),
    toolName: String(data.capability ?? 'tool'),
    status: data.status === 'completed' ? 'success' : data.status === 'failed' ? 'failure' : String(data.status ?? 'unknown'),
    durationMs: data.duration_ms,
    parentCallId: shell?.callId,
  }, index);
}

/** `output` repeats the turn's replies, so it is only worth a row when none of them was recorded. */
function addFallbackOutput(draft: Draft, record: TranscriptRecord): void {
  const output = recordText(record, 'output');
  const replied = draft.turn.entries.some((entry) => entry.type === 'step' && entry.text.length > 0);
  if (output && !replied) openStep(draft, record).text.push(record);
}

function closeTurn(draft: Draft, record: TranscriptRecord, status: TraceTurn['status']): void {
  const { turn } = draft;
  turn.status = status;
  draft.ended = true;
  turn.durationMs = recordNumber(record, 'duration_ms') ?? null;
  turn.firstTokenMs = recordNumber(record, 'waiting_ms') ?? null;
  const input = recordNumber(record, 'input_tokens');
  const output = recordNumber(record, 'output_tokens');
  if (input === undefined && output === undefined) return;
  turn.usage = {
    input: input ?? 0,
    output: output ?? 0,
    cached: recordNumber(record, 'cached_tokens') ?? 0,
    cost: recordNumber(record, 'cost_usd') ?? 0,
  };
}

function finish(draft: Draft, running: boolean): void {
  const { turn } = draft;
  if (!draft.ended) turn.status = running ? 'running' : 'cancelled';
  if (turn.status === 'running' && draft.compression) turn.entries.push({ ...draft.compression, span: draft.compression.span && { ...draft.compression.span, end: null } });
  if (turn.untimed || draft.lastTs === null) {
    turn.span = null;
    return;
  }
  const start = turn.span?.start ?? firstTs(turn) ?? draft.lastTs;
  turn.span = { start, end: turn.status === 'running' ? null : Math.max(start, draft.lastTs) };
  // Without the opening record the elapsed time would be measured from the middle of the turn.
  if (turn.durationMs === null && turn.head.record && turn.status !== 'running') turn.durationMs = Math.max(0, draft.lastTs - start);
}

function firstTs(turn: TraceTurn): number | null {
  for (const entry of turn.entries) if (entry.span) return entry.span.start;
  return null;
}

function statsOf(turns: TraceTurn[], index: CallIndex): TraceStats {
  const usage: TraceUsage = { input: 0, output: 0, cached: 0, cost: 0 };
  let replies = 0;
  for (const turn of turns) {
    for (const entry of turn.entries) if (entry.type === 'step') replies += 1 + entry.silentSpans.length;
    if (!turn.usage || turn.inherited) continue;
    usage.input += turn.usage.input;
    usage.output += turn.usage.output;
    usage.cached += turn.usage.cached;
    usage.cost += turn.usage.cost;
  }
  const calls = [...index.turnOf.keys()];
  const errors = turns.reduce((sum, turn) => sum + turn.entries.filter((entry) => entry.type === 'note' && entry.kind === 'error').length, 0);
  return { turns: turns.length, replies, calls: calls.length, failed: calls.filter((call) => call.status === 'failed').length + errors, usage };
}

function note(record: TranscriptRecord, kind: TraceNote['kind'], label: string, text: string,
              options: { inputIndex?: number; recordless?: boolean } = {}): TraceNote {
  const ts = options.recordless ? null : timeOf(record);
  return {
    type: 'note',
    id: options.recordless ? `h:${record.turn_id ?? record.seq}` : `n:${record.seq}:${options.inputIndex ?? 0}`,
    kind,
    label,
    text,
    record: options.recordless ? null : record,
    inputIndex: options.inputIndex ?? null,
    span: ts === null ? null : { start: ts, end: ts },
  };
}

/** Projected history is stamped with the moment it was rebuilt, which says nothing about the turn. */
function timeOf(record: TranscriptRecord): number | null {
  if (record.synthetic === true || record.seq < 0) return null;
  return typeof record.ts === 'number' && record.ts > 0 ? record.ts : null;
}

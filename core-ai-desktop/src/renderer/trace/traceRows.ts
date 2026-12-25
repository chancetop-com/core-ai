// Trace model to screen rows: one line per input, reply and call, in the order they happened, plus
// the fold and search rules that decide which of them are listed. Pure.
import { recordText, type TranscriptRecord } from '../transcript/records';
import { toolSummary } from '../chat/transcriptView';
import type { TraceStatus } from './traceOutcome';
import type { TraceCall, TraceModel, TraceNote, TraceSpan, TraceStep, TraceTurn } from './traceModel';

export type TraceRowKind = 'user' | 'context' | 'assistant' | 'tool' | 'subtool' | 'error';
export type TraceLane = 'input' | 'model' | 'tools';

/** What the three toolbar switches fold: a turn's body, a reply's calls, a call's nested calls. */
export type TraceLevel = 'turns' | 'calls' | 'subcalls';

export interface TraceRow {
  id: string;
  kind: TraceRowKind;
  lane: TraceLane;
  turn: TraceTurn;
  source: TraceNote | TraceStep | TraceCall;
  /** Rows this one is nested under, outermost first; folding any of them hides it. */
  ancestors: Array<{ level: TraceLevel; id: string }>;
  /** The level this row's own children fold at, when it has any. */
  folds: TraceLevel | null;
  childCount: number;
  depth: number;
  title: string;
  summary: string;
  output: string;
  /** Shown instead of a summary the model never wrote: reasoning, or the fact that it only called tools. */
  muted: boolean;
  status: TraceStatus;
  note: string | null;
  durationMs: number | null;
  span: TraceSpan | null;
  startsTurn: boolean;
  startsStep: boolean;
}

export interface TraceFold {
  /** Default per level; the exceptions are the rows the user toggled one by one. */
  folded: Record<TraceLevel, boolean>;
  exceptions: Record<TraceLevel, Set<string>>;
}

/** The trailing reply that is being generated but has not reached the log yet. */
export const PENDING_ROW_ID = 'pending';

const LINE_LIMIT = 320;

/** Rows are rebuilt on every sync while the records behind them stay the same objects. */
const lineCache = new WeakMap<TranscriptRecord, string>();

function cachedLine(record: TranscriptRecord | null, compute: (record: TranscriptRecord) => string): string {
  if (!record) return '';
  let line = lineCache.get(record);
  if (line === undefined) {
    line = compute(record);
    lineCache.set(record, line);
  }
  return line;
}

function argumentsLine(record: TranscriptRecord): string {
  const args = recordText(record, 'arguments');
  return toolSummary(args) || oneLine(args);
}

export function emptyFold(): TraceFold {
  return {
    folded: { turns: false, calls: false, subcalls: false },
    exceptions: { turns: new Set(), calls: new Set(), subcalls: new Set() },
  };
}

export function isFolded(fold: TraceFold, level: TraceLevel, id: string): boolean {
  return fold.folded[level] !== fold.exceptions[level].has(id);
}

export function toggleFold(fold: TraceFold, level: TraceLevel, id: string): void {
  if (!fold.exceptions[level].delete(id)) fold.exceptions[level].add(id);
}

export function setLevelFolded(fold: TraceFold, level: TraceLevel, folded: boolean): void {
  fold.folded[level] = folded;
  fold.exceptions[level].clear();
}

/** Opens every ancestor of a row, so a jump from the timeline always lands on something visible. */
export function revealRow(fold: TraceFold, row: TraceRow): void {
  for (const ancestor of row.ancestors) {
    if (isFolded(fold, ancestor.level, ancestor.id)) toggleFold(fold, ancestor.level, ancestor.id);
  }
}

export function buildRows(model: TraceModel): TraceRow[] {
  const rows: TraceRow[] = [];
  for (const turn of model.turns) {
    const head = noteRow(turn, turn.head, []);
    head.startsTurn = true;
    const headIndex = rows.length;
    rows.push(head);
    const inTurn = [{ level: 'turns' as const, id: head.id }];
    for (const entry of turn.entries) {
      if (entry.type === 'note') rows.push(noteRow(turn, entry, inTurn));
      else addStep(rows, turn, entry, inTurn);
    }
    if (turn.status === 'running' && isGenerating(turn)) rows.push(pendingRow(turn, inTurn));
    head.childCount = rows.length - headIndex - 1;
    if (head.childCount > 0) head.folds = 'turns';
  }
  return rows;
}

/** Nothing of the main agent is executing, so the model must be the one working. */
function isGenerating(turn: TraceTurn): boolean {
  return turn.entries.every((entry) => entry.type === 'note'
    ? entry.span?.end !== null
    : entry.calls.every((call) => call.orphan || call.status !== 'running'));
}

function pendingRow(turn: TraceTurn, ancestors: TraceRow['ancestors']): TraceRow {
  const since = lastActivity(turn);
  const step: TraceStep = { type: 'step', id: PENDING_ROW_ID, text: [], reasoning: [], calls: [], span: since === null ? null : { start: since, end: null }, silentSpans: [] };
  return {
    ...baseRow(turn, step, 'assistant', 'model', ancestors),
    summary: 'Generating…', muted: true, status: 'running', span: step.span, startsStep: true,
  };
}

function lastActivity(turn: TraceTurn): number | null {
  let latest = turn.span?.start ?? null;
  const visit = (span: TraceSpan | null): void => {
    if (span?.end) latest = Math.max(latest ?? span.end, span.end);
  };
  for (const entry of turn.entries) {
    visit(entry.span);
    if (entry.type === 'step') for (const call of entry.calls) visit(call.span);
  }
  return latest;
}

function addStep(rows: TraceRow[], turn: TraceTurn, step: TraceStep, inTurn: TraceRow['ancestors']): void {
  const text = joined(step.text, 'text') || joined(step.text, 'output');
  const reasoning = joined(step.reasoning, 'reasoning');
  const row: TraceRow = {
    ...baseRow(turn, step, 'assistant', 'model', inTurn),
    summary: oneLine(text || reasoning) || 'Called tools without a message',
    muted: !text,
    durationMs: step.span?.end ? step.span.end - step.span.start : null,
    span: step.span,
    startsStep: true,
    folds: step.calls.length ? 'calls' : null,
    childCount: step.calls.length,
  };
  rows.push(row);
  const inStep = [...inTurn, { level: 'calls' as const, id: row.id }];
  for (const call of step.calls) addCall(rows, turn, call, inStep, call.orphan ? 1 : 0);
}

function addCall(rows: TraceRow[], turn: TraceTurn, call: TraceCall, ancestors: TraceRow['ancestors'], depth: number): void {
  const row: TraceRow = {
    ...baseRow(turn, call, depth > 0 ? 'subtool' : 'tool', 'tools', ancestors),
    depth,
    title: call.name,
    summary: cachedLine(call.start, argumentsLine),
    output: cachedLine(call.result, (record) => oneLine(recordText(record, 'result'))),
    status: call.status,
    note: call.taskStatus && call.status === 'background' ? `background · ${call.taskStatus}` : call.note,
    durationMs: call.durationMs,
    span: call.span,
    folds: call.children.length ? 'subcalls' : null,
    childCount: call.children.length,
  };
  rows.push(row);
  const inCall = [...ancestors, { level: 'subcalls' as const, id: row.id }];
  for (const child of call.children) addCall(rows, turn, child, inCall, depth + 1);
}

function noteRow(turn: TraceTurn, note: TraceNote, ancestors: TraceRow['ancestors']): TraceRow {
  return {
    ...baseRow(turn, note, note.kind, 'input', ancestors),
    title: note.label === 'User' || note.label === 'Error' ? '' : note.label,
    summary: oneLine(note.text),
    muted: note.record === null,
    status: note.kind === 'error' ? 'failed' : note.span?.end === null ? 'running' : 'success',
    durationMs: note.span?.end && note.span.end > note.span.start ? note.span.end - note.span.start : null,
    span: note.span,
  };
}

function baseRow(turn: TraceTurn, source: TraceRow['source'], kind: TraceRowKind, lane: TraceLane,
                 ancestors: TraceRow['ancestors']): TraceRow {
  return {
    id: source.id, kind, lane, turn, source, ancestors, folds: null, childCount: 0, depth: 0, title: '', summary: '', output: '',
    muted: false, status: 'success', note: null, durationMs: null, span: null, startsTurn: false, startsStep: false,
  };
}

/**
 * With a query, only matching rows are listed and folding is ignored: a match hidden inside a folded
 * turn would read as "not found".
 */
export function visibleRows(rows: TraceRow[], fold: TraceFold, query: string): TraceRow[] {
  const pattern = searchPattern(query);
  if (pattern) return rows.filter((row) => matches(row, pattern));
  return rows.filter((row) => !row.ancestors.some((ancestor) => isFolded(fold, ancestor.level, ancestor.id)));
}

export function searchPattern(query: string): RegExp | null {
  const text = query.trim();
  return text ? new RegExp(text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'), 'i') : null;
}

function matches(row: TraceRow, pattern: RegExp): boolean {
  if (pattern.test(row.title) || (row.note !== null && pattern.test(row.note))) return true;
  const { source } = row;
  if (source.type === 'note') return pattern.test(source.text);
  if (source.type === 'step') {
    return source.text.some((record) => pattern.test(recordText(record, 'text') ?? recordText(record, 'output') ?? ''))
      || source.reasoning.some((record) => pattern.test(recordText(record, 'reasoning') ?? ''));
  }
  return pattern.test((source.start && recordText(source.start, 'arguments')) ?? '')
    || pattern.test((source.result && recordText(source.result, 'result')) ?? '');
}

function joined(records: TranscriptRecord[], field: string): string {
  return records.map((record) => recordText(record, field) ?? '').filter(Boolean).join('\n\n');
}

/** Collapses only as much of a text as a single line can show; results run to tens of kilobytes. */
export function oneLine(text: string | undefined): string {
  if (!text) return '';
  const line = text.slice(0, LINE_LIMIT * 4).replace(/\s+/g, ' ').trim();
  return line.length > LINE_LIMIT ? `${line.slice(0, LINE_LIMIT)}…` : line;
}

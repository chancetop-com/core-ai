// Lays the trace out on the three-lane timeline. Two readings of the same steps: in sequence, every
// step gets an equal cell so the shape of the work is legible; by duration, width is time, so what
// was slow is.
import type { TraceModel, TraceSpan, TraceTurn } from './traceModel';
import type { TraceLane, TraceRow } from './traceRows';

export type TimelineMode = 'sequence' | 'duration';

export interface TimelineCell {
  rowId: string;
  lane: TraceLane;
  x: number;
  width: number;
  tone: 'input' | 'model' | 'tool' | 'subtool' | 'failed' | 'waiting';
  running: boolean;
  /** The time this bar stands for; a row can have several. Absent in sequence, where width is not time. */
  span: TraceSpan | null;
}

export interface TimelineLayout {
  cells: TimelineCell[];
  /** Left edge of every turn after the first, for the separators. */
  breaks: number[];
  width: number;
}

export const CELL_WIDTH = 14;
const CELL_GAP = 2;
const MIN_BAR = 2;
/** Idle time between turns is compressed to this: a session can span days, and its pauses are not work. */
const TURN_GAP = 14;
/** Enough room per step that a long turn scrolls instead of collapsing into slivers. */
const DURATION_PX_PER_ROW = 5;

export function sequenceLayout(rows: TraceRow[], viewport: number): TimelineLayout {
  const cells: TimelineCell[] = [];
  const breaks: number[] = [];
  rows.forEach((row, index) => {
    if (row.startsTurn && index > 0) breaks.push(index * CELL_WIDTH - CELL_GAP / 2);
    cells.push({ rowId: row.id, lane: row.lane, x: index * CELL_WIDTH, width: CELL_WIDTH - CELL_GAP, tone: toneOf(row), running: row.status === 'running', span: null });
  });
  return { cells, breaks, width: Math.max(viewport, rows.length * CELL_WIDTH) };
}

export function durationLayout(model: TraceModel, rows: TraceRow[], viewport: number, now: number): TimelineLayout {
  const turns = model.turns.filter((turn): turn is TraceTurn & { span: TraceSpan } => turn.span !== null);
  const gaps = Math.max(0, turns.length - 1) * TURN_GAP;
  const lengths = turns.map((turn) => Math.max(1, (turn.span.end ?? now) - turn.span.start));
  const total = lengths.reduce((sum, length) => sum + length, 0);
  const width = Math.max(viewport, rows.length * DURATION_PX_PER_ROW + gaps);
  const scale = total > 0 ? Math.max(0, width - gaps) / total : 0;
  const origins = new Map<TraceTurn, number>();
  const breaks: number[] = [];
  let x = 0;
  turns.forEach((turn, index) => {
    if (index > 0) {
      breaks.push(x + TURN_GAP / 2);
      x += TURN_GAP;
    }
    origins.set(turn, x);
    x += lengths[index] * scale;
  });
  const cells: TimelineCell[] = [];
  for (const row of rows) {
    const origin = origins.get(row.turn);
    if (origin === undefined || !row.turn.span) continue;
    const base = row.turn.span.start;
    // Memory updates and background calls are filed under a turn they outlive; they sit at its end
    // instead of being drawn across the turns that follow.
    const limit = origin + Math.max(1, (row.turn.span.end ?? now) - base) * scale;
    const at = (ts: number): number => Math.min(limit, origin + Math.max(0, ts - base) * scale);
    const place = (span: TraceSpan, tone: TimelineCell['tone']): void => {
      const x = Math.min(at(span.start), Math.max(origin, limit - MIN_BAR));
      cells.push({ rowId: row.id, lane: row.lane, x, width: Math.max(MIN_BAR, at(span.end ?? now) - x), tone, running: span.end === null, span });
    };
    if (row.source.type === 'call' && row.source.wait) place(row.source.wait, 'waiting');
    if (row.span) place(row.span, toneOf(row));
    if (row.source.type === 'step') for (const span of row.source.silentSpans) place(span, 'model');
  }
  return { cells, breaks, width };
}

function toneOf(row: TraceRow): TimelineCell['tone'] {
  if (row.status === 'failed' || row.status === 'denied') return 'failed';
  if (row.kind === 'subtool') return 'subtool';
  if (row.lane === 'tools') return 'tool';
  return row.lane === 'model' ? 'model' : 'input';
}

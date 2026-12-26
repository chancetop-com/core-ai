// Reads the usage-bearing records of a session transcript (<session>.events.jsonl). The engine only
// ever appends to that file, so a reader that remembers its offset parses each turn exactly once.
import { readLines } from '../io/jsonLines';

export interface TurnStart {
  kind: 'start';
  turnId: string;
  at: number;
  model: string | null;
  automatic: boolean;
}

export interface TurnEnd {
  kind: 'end';
  turnId: string;
  at: number;
  status: 'completed' | 'failed' | 'cancelled';
  durationMs: number | null;
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
  costUsd: number;
}

export type TurnRecord = TurnStart | TurnEnd;

export interface TranscriptChunk {
  records: TurnRecord[];
  /** Offset just past the last complete line; a half-written tail is left for the next read. */
  offset: number;
}

const MARKERS = ['"kind":"turn_start"', '"kind":"turn_complete"', '"kind":"error"'];

export async function readTurnRecords(file: string, from: number): Promise<TranscriptChunk> {
  const records: TurnRecord[] = [];
  const offset = await readLines(file, from, (line) => {
    const record = parseTurnRecord(line.toString('utf8'));
    if (record) records.push(record);
  });
  return { records, offset };
}

export function parseTurnRecord(line: string): TurnRecord | null {
  // Tool output and answers make up nearly all of a transcript; skip them without parsing JSON.
  if (!MARKERS.some((marker) => line.includes(marker))) return null;
  let record: Record<string, unknown>;
  try {
    const parsed: unknown = JSON.parse(line);
    if (!parsed || typeof parsed !== 'object') return null;
    record = parsed as Record<string, unknown>;
  } catch {
    return null;
  }
  const turnId = typeof record.turn_id === 'string' ? record.turn_id : null;
  const at = finite(record.ts);
  // A fork copies its parent's turns; they were already counted where they ran. Turns taken over from another
  // client carry neither the time they ran at nor what they used.
  if (!turnId || at === null || record.inherited === true || record.synthetic === true) return null;
  if (record.kind === 'turn_start') {
    const model = typeof record.model === 'string' && record.model.trim() ? record.model.trim() : null;
    return { kind: 'start', turnId, at, model, automatic: record.source !== undefined && record.source !== 'user' };
  }
  if (record.kind === 'turn_complete') return turnEnd(record, turnId, at, record.cancelled === true ? 'cancelled' : 'completed');
  // Only a terminal error ends the turn; the tokens spent up to it are on the record.
  if (record.kind === 'error' && record.terminal === true) return turnEnd(record, turnId, at, 'failed');
  return null;
}

function turnEnd(record: Record<string, unknown>, turnId: string, at: number, status: TurnEnd['status']): TurnEnd {
  return {
    kind: 'end',
    turnId,
    at,
    status,
    durationMs: finite(record.duration_ms),
    inputTokens: amount(record.input_tokens),
    outputTokens: amount(record.output_tokens),
    cachedTokens: amount(record.cached_tokens),
    costUsd: amount(record.cost_usd),
  };
}

function finite(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

function amount(value: unknown): number {
  return Math.max(0, finite(value) ?? 0);
}

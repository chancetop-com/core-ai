// Reads model calls from an Antigravity conversation database. Google does not document this format
// (protobuf blobs inside SQLite), so every row must pass a consistency check before it is trusted:
// a changed format has to surface as "unreadable", never as wrong numbers.
import { existsSync, statSync } from 'node:fs';
import { DatabaseSync } from 'node:sqlite';
import { pathToFileURL } from 'node:url';
import type { ModelCall } from './calls';

export class UnknownFormatError extends Error {}

type Field = { field: number; value: number | Buffer };

// Field numbers, as observed in agy 1.6.4 and the Antigravity app of December 2026.
const GENERATION = { call: 1, steps: 2 };
const CALL = { usage: 4, modelId: 19, modelName: 21 };
const USAGE = { newInput: 2, output: 3, cachedInput: 5, thinking: 9, answer: 10 };
const STEP_CREATED = 1;

/** Calls from generation `fromIndex` on, and the index to continue from: the last one may still grow. */
export function antigravityCalls(file: string, conversationId: string, fromIndex: number): { calls: ModelCall[]; nextIndex: number } {
  const db = openReadOnly(file);
  try {
    const last = db.prepare('SELECT MAX(idx) AS last FROM gen_metadata').get() as { last: number | null };
    if (last.last === null) return { calls: [], nextIndex: 0 };
    // Undoing in Antigravity drops generations and reuses their numbers.
    const start = fromIndex > last.last ? 0 : fromIndex;
    const step = db.prepare('SELECT metadata FROM steps WHERE idx = ?');
    let at = statSync(file).mtimeMs;
    const calls: ModelCall[] = [];
    for (const row of db.prepare('SELECT idx, data FROM gen_metadata WHERE idx >= ? ORDER BY idx').iterate(start)) {
      const { idx, data } = row as { idx: number; data: Uint8Array };
      const generation = decode(Buffer.from(data));
      const call = bytes(generation, GENERATION.call);
      const usage = call && bytes(decode(call), CALL.usage);
      // A generation that failed or has only just started spent nothing.
      if (!call || !usage) continue;
      const counts = modelUsage(decode(call), decode(usage));
      if (counts.inputTokens + counts.outputTokens === 0) continue;
      at = stepTime(generation, (index) => (step.get(index) as { metadata: Uint8Array | null } | undefined)?.metadata ?? null) ?? at;
      calls.push({ tool: 'antigravity', id: `${conversationId}/${idx}`, at, ...counts });
    }
    return { calls, nextIndex: last.last };
  } finally {
    db.close();
  }
}

function modelUsage(call: Field[], usage: Field[]): Pick<ModelCall, 'model' | 'inputTokens' | 'outputTokens' | 'cachedTokens'> {
  const model = bytes(call, CALL.modelId)?.toString('utf8') ?? bytes(call, CALL.modelName)?.toString('utf8');
  if (!model || !/^[\w][\w .:()/-]{1,79}$/.test(model)) throw new UnknownFormatError('no model name');
  const outputTokens = int(usage, USAGE.output);
  if (outputTokens !== int(usage, USAGE.thinking) + int(usage, USAGE.answer)) throw new UnknownFormatError('token counts do not add up');
  const cachedTokens = int(usage, USAGE.cachedInput);
  return { model, inputTokens: int(usage, USAGE.newInput) + cachedTokens, outputTokens, cachedTokens };
}

function stepTime(generation: Field[], metadataOf: (index: number) => Uint8Array | null): number | null {
  const steps = generation.find((entry) => entry.field === GENERATION.steps)?.value;
  if (steps === undefined) return null;
  const metadata = metadataOf(typeof steps === 'number' ? steps : varint(steps, 0).value);
  const created = metadata && bytes(decode(Buffer.from(metadata)), STEP_CREATED);
  const seconds = created ? int(decode(created), 1) : 0;
  return seconds > 0 ? seconds * 1000 : null;
}

/** A database nobody has open is read as immutable, or SQLite would leave side files next to it. */
function openReadOnly(file: string): DatabaseSync {
  const url = pathToFileURL(file);
  if (!existsSync(`${file}-wal`)) url.searchParams.set('immutable', '1');
  return new DatabaseSync(url, { readOnly: true });
}

function decode(buffer: Buffer): Field[] {
  const fields: Field[] = [];
  let offset = 0;
  while (offset < buffer.length) {
    const tag = varint(buffer, offset);
    offset = tag.next;
    const field = Math.floor(tag.value / 8);
    const wire = tag.value % 8;
    if (wire === 0) {
      const { value, next } = varint(buffer, offset);
      fields.push({ field, value });
      offset = next;
    } else if (wire === 2) {
      const size = varint(buffer, offset);
      const end = size.next + size.value;
      if (end > buffer.length) throw new UnknownFormatError('truncated field');
      fields.push({ field, value: buffer.subarray(size.next, end) });
      offset = end;
    } else if (wire === 1 || wire === 5) {
      offset += wire === 1 ? 8 : 4;
    } else {
      throw new UnknownFormatError(`wire type ${wire}`);
    }
  }
  return fields;
}

/** 64-bit values lose their low digits here; the counts and seconds this module reads are far smaller. */
function varint(buffer: Buffer, start: number): { value: number; next: number } {
  let value = 0;
  let scale = 1;
  for (let offset = start; offset < buffer.length && offset < start + 10; offset++) {
    value += (buffer[offset] & 0x7f) * scale;
    if (buffer[offset] < 0x80) return { value, next: offset + 1 };
    scale *= 128;
  }
  throw new UnknownFormatError('bad varint');
}

function bytes(fields: Field[], field: number): Buffer | null {
  const value = fields.find((entry) => entry.field === field)?.value;
  return Buffer.isBuffer(value) ? value : null;
}

function int(fields: Field[], field: number): number {
  const value = fields.find((entry) => entry.field === field)?.value;
  return typeof value === 'number' ? value : 0;
}

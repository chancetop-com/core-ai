// Turns the lines of a Claude Code or Codex session file into the model calls they record. A line that
// carries usage is never dropped for lacking something else: that would silently understate the total.
import type { PlanId } from '../../shared/planQuota';

export interface ModelCall {
  tool: PlanId;
  /** The vendor's response id: copies of a session (a fork, a resume) repeat it, so it counts once. */
  id: string;
  at: number;
  model: string;
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
}

/** Reads one session file line by line; `model` is what a resumed read has to start with. */
export interface CallParser {
  parse(line: Buffer): ModelCall | null;
  readonly model: string | null;
}

type Json = Record<string, unknown>;

/** Stored when a record names no model and nothing before it did either. */
export const UNKNOWN_MODEL = 'unknown';

const CLAUDE_MARKER = Buffer.from('"type":"assistant"');
const CODEX_MARKER = Buffer.from('"token_usage_record"');
const CODEX_TURN_MARKER = Buffer.from('"turn_context"');
/** Codex names the record type at the start of the line; the rest can be megabytes of tool output. */
const CODEX_HEAD_BYTES = 256;

/** Claude Code writes one line per content block, each repeating the message id and its usage so far. */
function claudeCall(line: Buffer): ModelCall | null {
  if (!line.includes(CLAUDE_MARKER)) return null;
  const record = parse(line);
  const message = object(record?.message);
  const usage = object(message?.usage);
  const id = text(message?.id) ?? text(record?.requestId) ?? text(record?.uuid);
  const model = text(message?.model) ?? UNKNOWN_MODEL;
  const at = time(record?.timestamp);
  if (record?.type !== 'assistant' || !usage || id === null || at === null) return null;
  // Claude Code signs the messages it writes itself (errors, local commands) with a placeholder model.
  if (model === '<synthetic>') return null;
  const cachedTokens = count(usage.cache_read_input_tokens);
  return {
    tool: 'claude',
    id,
    at,
    model,
    inputTokens: count(usage.input_tokens) + count(usage.cache_creation_input_tokens) + cachedTokens,
    outputTokens: count(usage.output_tokens),
    cachedTokens,
  };
}

export function claudeParser(): CallParser {
  return { parse: claudeCall, model: null };
}

/** Earlier Codex versions name the model only in the turn context that precedes the usage records. */
export function codexParser(resumedModel: string | null): CallParser {
  let model = resumedModel;
  return {
    get model() {
      return model;
    },
    parse(line) {
      const head = line.subarray(0, CODEX_HEAD_BYTES);
      if (head.includes(CODEX_TURN_MARKER)) {
        const record = parse(line);
        if (record?.type === 'turn_context') model = text(object(record.payload)?.model) ?? model;
        return null;
      }
      if (!head.includes(CODEX_MARKER)) return null;
      const record = parse(line);
      const payload = object(record?.payload);
      const usage = object(payload?.usage);
      const at = time(record?.timestamp);
      if (record?.type !== 'token_usage_record' || !usage || at === null) return null;
      return {
        tool: 'codex',
        id: text(payload?.response_id) ?? `${text(payload?.thread_id) ?? ''}#${String(record.ordinal ?? record.timestamp)}`,
        at,
        model: text(payload?.model) ?? model ?? UNKNOWN_MODEL,
        inputTokens: count(usage.input_tokens),
        outputTokens: count(usage.output_tokens),
        cachedTokens: count(usage.cached_input_tokens),
      };
    },
  };
}

function parse(line: Buffer): Json | null {
  try {
    return object(JSON.parse(line.toString('utf8')));
  } catch {
    return null;
  }
}

function object(value: unknown): Json | null {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Json : null;
}

function text(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value.trim() : null;
}

function count(value: unknown): number {
  return typeof value === 'number' && Number.isFinite(value) && value > 0 ? value : 0;
}

function time(value: unknown): number | null {
  const at = typeof value === 'string' ? Date.parse(value) : Number.NaN;
  return Number.isFinite(at) ? at : null;
}

// Reads each subscription's remaining allowance through the interface its own CLI publishes for that:
//   Claude Code  claude -p /usage            -> usage_report on the assistant message
//   Codex        codex app-server            -> account/rateLimits/read
//   Antigravity  agy usage --json
// None of them runs a model turn. The CLI keeps its credentials to itself: nothing here reads a token,
// a keychain entry or an auth file, and account ids or e-mail addresses in the output are not kept.
import { windowLabel, type PlanInfo, type PlanReading, type PlanWindow, type PlanWindowGroup } from '../../shared/planQuota';
import type { CliResult, CliRunner } from './cliSession';

export interface PlanReader extends PlanInfo {
  executable: string;
  read: (file: string, run: CliRunner) => Promise<PlanReading>;
}

type Json = Record<string, unknown>;

/** Generous on purpose: a busy machine can take this long to start a CLI, and nothing waits on it. */
const TIMEOUT_MS = 60_000;
const FIVE_HOURS = 300;
const WEEK = 10_080;

export const PLAN_READERS: readonly PlanReader[] = [
  { id: 'claude', name: 'Claude Code', executable: 'claude', signIn: 'claude auth login', read: readClaude },
  { id: 'codex', name: 'Codex', executable: 'codex', signIn: 'codex login', read: readCodex },
  { id: 'antigravity', name: 'Antigravity', executable: 'agy', signIn: 'agy login', read: readAntigravity },
];

// ---------- Claude Code ----------

async function readClaude(file: string, run: CliRunner): Promise<PlanReading> {
  const status = object(parse((await run(file, ['auth', 'status', '--json'], TIMEOUT_MS)).stdout));
  if (status?.loggedIn === false) return { state: 'signed_out' };
  // Safe mode leaves the user's hooks, plugins and MCP servers out of a read that needs none of them.
  const usage = await run(file,
    ['-p', '/usage', '--safe-mode', '--no-session-persistence', '--output-format', 'stream-json', '--verbose'], TIMEOUT_MS);
  const report = usage.stdout.split('\n').map((line) => object(object(parse(line))?.usage_report)).find((entry) => entry);
  if (!report) return failure(usage, 'This version of Claude Code does not report plan usage. Update it and try again.');
  const limits = object(report.rate_limits)?.limits;
  if (!Array.isArray(limits)) {
    return status?.authMethod === 'claude.ai'
      ? { state: 'error', message: 'Claude Code could not get your plan usage right now.' }
      : { state: 'no_limits' };
  }
  const windows = limits.map(object).flatMap((limit) => limit ? claudeWindow(limit) : []);
  return reading([{ label: null, models: [], windows }], titleCase(status?.subscriptionType), false);
}

function claudeWindow(limit: Json): PlanWindow[] {
  const usedPercent = number(limit.percent);
  if (usedPercent === null) return [];
  const kind = text(limit.kind) ?? 'limit';
  const scope = object(limit.scope);
  const scoped = text(object(scope?.model)?.display_name) ?? text(object(scope?.surface)?.display_name);
  const base = kind === 'session' ? windowLabel(FIVE_HOURS) : kind.startsWith('weekly') ? windowLabel(WEEK) : titleCase(kind) ?? kind;
  const covers = scoped ?? (kind === 'weekly_all' ? 'all models' : null);
  return [{ label: covers ? `${base} · ${covers}` : base, usedPercent, resetsAt: isoTime(limit.resets_at) }];
}

// ---------- Codex ----------

async function readCodex(file: string, run: CliRunner): Promise<PlanReading> {
  let answer: Json | null = null;
  const result = await run(file, ['app-server'], TIMEOUT_MS, {
    open: [JSON.stringify({ id: 1, method: 'initialize', params: { clientInfo: { name: 'core_ai_desktop', title: 'core-ai-desktop', version: '1' } } })],
    onLine: (line) => {
      const message = object(parse(line));
      if (message?.id === 1 && message.result) {
        return [
          JSON.stringify({ method: 'initialized' }),
          JSON.stringify({ id: 2, method: 'account/rateLimits/read', params: { excludeResetCreditDetails: true } }),
        ];
      }
      if (message?.id !== 1 && message?.id !== 2) return [];
      answer = message;
      return 'done';
    },
  });
  // Assigned inside the callback, which control-flow analysis cannot see.
  const response = answer as Json | null;
  const error = object(response?.error);
  if (error) {
    const message = text(error.message) ?? 'Codex did not return your limits.';
    return /authentication required|not logged in/i.test(message) ? { state: 'signed_out' } : { state: 'error', message };
  }
  const limits = object(response?.result);
  if (!limits) return failure(result, 'Codex did not return your limits.');
  return codexReading(limits);
}

function codexReading(result: Json): PlanReading {
  const main = object(result.rateLimits);
  const byId = Object.entries(object(result.rateLimitsByLimitId) ?? {}).flatMap(([id, value]) => {
    const snapshot = object(value);
    return snapshot ? [{ id, snapshot }] : [];
  });
  const snapshots = byId.length ? byId : main ? [{ id: text(main.limitId) ?? 'codex', snapshot: main }] : [];
  const mainId = text(main?.limitId) ?? 'codex';
  const groups = snapshots.map(({ id, snapshot }) => ({
    label: id === mainId ? null : text(snapshot.limitName) ?? id,
    models: [],
    windows: [snapshot.primary, snapshot.secondary].map(object).flatMap((entry) => entry ? codexWindow(entry) : []),
  }));
  // The backend's own verdict; a percentage under 100 does not mean the plan can be used.
  return reading(groups, codexTier(main?.planType), result.ordinaryUsageAllowed === false);
}

function codexWindow(entry: Json): PlanWindow[] {
  const usedPercent = number(entry.usedPercent);
  if (usedPercent === null) return [];
  const minutes = number(entry.windowDurationMins);
  const resetsAt = number(entry.resetsAt);
  return [{ label: minutes ? windowLabel(minutes) : 'Limit', usedPercent, resetsAt: resetsAt === null ? null : resetsAt * 1000 }];
}

/** Only the tiers whose id is also their public name; an internal id would mean nothing to the reader. */
function codexTier(value: unknown): string | null {
  return ['free', 'go', 'plus', 'pro', 'team', 'business', 'enterprise', 'edu'].includes(String(value)) ? titleCase(value) : null;
}

// ---------- Antigravity ----------

async function readAntigravity(file: string, run: CliRunner): Promise<PlanReading> {
  const result = await run(file, ['usage', '--json'], TIMEOUT_MS);
  if (/please sign in/i.test(result.stderr)) return { state: 'signed_out' };
  const output = object(parse(result.stdout));
  if (!output) return failure(result, 'Antigravity did not return your quota.');
  const groups = object(object(output.command)?.data)?.groups;
  if (!Array.isArray(groups)) return { state: 'no_limits' };
  return reading(groups.map(object).flatMap((group) => {
    if (!group || !Array.isArray(group.buckets)) return [];
    const windows = group.buckets.map(object).flatMap((bucket) => bucket ? antigravityWindow(bucket) : []);
    return [{ label: text(group.name), models: listedModels(group.description), windows: windows.sort((a, b) => a.minutes - b.minutes).map(({ minutes: _minutes, ...window }) => window) }];
  }), null, false);
}

/** The CLI lists a group's models in prose: "Models within this group: A, B". */
function listedModels(description: unknown): string[] {
  const list = /^Models within this group:\s*(.+)$/i.exec(text(description) ?? '')?.[1];
  return list ? list.split(',').map((name) => name.trim()).filter(Boolean) : [];
}

function antigravityWindow(bucket: Json): Array<PlanWindow & { minutes: number }> {
  const remaining = number(bucket.remaining_fraction);
  if (remaining === null) return [];
  const minutes = bucket.window === '5h' ? FIVE_HOURS : bucket.window === 'weekly' ? WEEK : null;
  return [{
    label: minutes ? windowLabel(minutes) : text(bucket.name) ?? 'Limit',
    usedPercent: (1 - remaining) * 100,
    resetsAt: isoTime(bucket.reset_time),
    minutes: minutes ?? Number.MAX_SAFE_INTEGER,
  }];
}

// ---------- shared ----------

function reading(groups: PlanWindowGroup[], tier: string | null, blocked: boolean): PlanReading {
  const filled = groups.filter((group) => group.windows.length > 0);
  return filled.length || blocked ? { state: 'ok', tier, blocked, groups: filled } : { state: 'no_limits' };
}

function failure(result: CliResult, fallback: string): PlanReading {
  if (result.timedOut) return { state: 'error', message: 'It took too long to answer.' };
  const lines = result.code === 0 ? [] : result.stderr.split('\n').map((line) => line.trim()).filter(Boolean);
  return { state: 'error', message: (lines.pop() ?? fallback).slice(0, 200) };
}

function parse(value: string): unknown {
  try {
    return JSON.parse(value);
  } catch {
    return null;
  }
}

function object(value: unknown): Json | null {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Json : null;
}

function number(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

function text(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value.trim() : null;
}

function isoTime(value: unknown): number | null {
  const time = typeof value === 'string' ? Date.parse(value) : Number.NaN;
  return Number.isFinite(time) ? time : null;
}

function titleCase(value: unknown): string | null {
  const words = text(value)?.split(/[_\s]+/);
  return words ? words.map((word) => word.charAt(0).toUpperCase() + word.slice(1)).join(' ') : null;
}

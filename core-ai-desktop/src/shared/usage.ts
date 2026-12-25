// Usage report contract shared by the main process (which aggregates) and the renderer (which draws),
// plus the pure time-window math and number formats both sides and the tests rely on.

export type UsageRange = 'today' | '7d' | '30d' | '90d' | 'all';
export type UsageBucketUnit = 'hour' | 'day' | 'month';
export type UsageStatus = 'completed' | 'failed' | 'cancelled' | 'running' | 'unfinished';

export interface UsageTotals {
  /** Every turn the agent ran; `automatic` is the part no user message started. */
  requests: number;
  automatic: number;
  completed: number;
  failed: number;
  cancelled: number;
  /** Still running, or the engine died before the turn reported a result. */
  open: number;
  /** All input, cached input included. */
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
  costUsd: number;
  /** Requests that used tokens but have no price, so `costUsd` is missing them. */
  unpriced: number;
}

export interface UsageBucket extends UsageTotals {
  /** Local start of the bucket, epoch milliseconds. */
  start: number;
}

export interface UsageBreakdownRow extends UsageTotals {
  /** Stable group id; null groups the turns that recorded no value for the dimension. */
  key: string | null;
  label: string | null;
}

/** One connection the app's chats ran on, split by the models it served. */
export interface UsageSource extends UsageBreakdownRow {
  models: UsageBreakdownRow[];
}

export interface UsageProject {
  key: string;
  workspace: string | null;
}

export interface UsageRequest {
  id: string;
  sessionId: string;
  title: string | null;
  project: UsageProject;
  model: string | null;
  connection: string | null;
  automatic: boolean;
  status: UsageStatus;
  startedAt: number;
  durationMs: number | null;
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
  costUsd: number;
  /** False once the session is deleted, or when its workspace is not open in this app. */
  openable: boolean;
}

export interface UsageQuery {
  range: UsageRange;
  /** Project key to scope to; null covers every project. */
  project?: string | null;
  /** How many of the latest requests to list. */
  requestLimit?: number;
}

export interface UsageReport {
  range: UsageRange;
  unit: UsageBucketUnit;
  totals: UsageTotals;
  buckets: UsageBucket[];
  sources: UsageSource[];
  projects: UsageBreakdownRow[];
  /** Every project with recorded usage, regardless of the query, so the filter never loses an option. */
  allProjects: UsageProject[];
  requests: UsageRequest[];
}

export interface CloudUsageDay {
  date: string;
  inputTokens: number;
  outputTokens: number;
  cachedTokens: number;
  costUsd: number;
}

export interface CloudModelUsage extends Omit<CloudUsageDay, 'date'> {
  /** Null for calls the server recorded without a model. */
  model: string | null;
  requests: number;
}

export interface CloudUsage {
  days: CloudUsageDay[];
  /** Null when the server is too old to report models. */
  models: CloudModelUsage[] | null;
}

export type UsageEnvelope<T> = { ok: true; result: T } | { ok: false; code: string; message: string };

const DAY_BUCKET_LIMIT = 62;
const MIN_ALL_DAYS = 7;

export function emptyTotals(): UsageTotals {
  return {
    requests: 0, automatic: 0, completed: 0, failed: 0, cancelled: 0, open: 0,
    inputTokens: 0, outputTokens: 0, cachedTokens: 0, costUsd: 0, unpriced: 0,
  };
}

export function totalTokens(totals: Pick<UsageTotals, 'inputTokens' | 'outputTokens'>): number {
  return totals.inputTokens + totals.outputTokens;
}

/** Share of finished requests that succeeded; cancelled ones are the user's choice, not a failure. */
export function successRate(totals: UsageTotals): number | null {
  const finished = totals.completed + totals.failed;
  return finished > 0 ? totals.completed / finished : null;
}

export function normalizeRange(value: unknown): UsageRange {
  return value === 'today' || value === '30d' || value === '90d' || value === 'all' ? value : '7d';
}

export function rangeDays(range: UsageRange): number | null {
  if (range === 'all') return null;
  return range === 'today' ? 1 : Number.parseInt(range, 10);
}

/** Local midnight of the first day in the window; null means no lower bound. */
export function rangeStart(range: UsageRange, now: number): number | null {
  const days = rangeDays(range);
  if (days === null) return null;
  const date = new Date(now);
  return new Date(date.getFullYear(), date.getMonth(), date.getDate() - (days - 1)).getTime();
}

/** Calendar arithmetic, never fixed 24h steps: a DST change must not shift or drop a day. */
export function bucketStarts(range: UsageRange, now: number, firstUsedAt: number | null): { unit: UsageBucketUnit; starts: number[] } {
  const today = new Date(now);
  if (range === 'today') {
    const starts = Array.from({ length: 24 }, (_, hour) =>
      new Date(today.getFullYear(), today.getMonth(), today.getDate(), hour).getTime());
    return { unit: 'hour', starts };
  }
  const days = rangeDays(range) ?? Math.max(MIN_ALL_DAYS, daysBetween(firstUsedAt ?? now, now) + 1);
  if (range !== 'all' || days <= DAY_BUCKET_LIMIT) {
    const starts = Array.from({ length: days }, (_, index) =>
      new Date(today.getFullYear(), today.getMonth(), today.getDate() - (days - 1 - index)).getTime());
    return { unit: 'day', starts };
  }
  const first = new Date(firstUsedAt ?? now);
  const months = (today.getFullYear() - first.getFullYear()) * 12 + today.getMonth() - first.getMonth() + 1;
  const starts = Array.from({ length: months }, (_, index) =>
    new Date(first.getFullYear(), first.getMonth() + index).getTime());
  return { unit: 'month', starts };
}

/** Index of the bucket holding `at`, or -1 when it falls before the first one. */
export function bucketIndex(starts: number[], at: number): number {
  let low = 0;
  let high = starts.length - 1;
  let found = -1;
  while (low <= high) {
    const middle = (low + high) >> 1;
    if (starts[middle] <= at) {
      found = middle;
      low = middle + 1;
    } else {
      high = middle - 1;
    }
  }
  return found;
}

function daysBetween(from: number, to: number): number {
  const a = new Date(from);
  const b = new Date(to);
  const utc = (date: Date): number => Date.UTC(date.getFullYear(), date.getMonth(), date.getDate());
  return Math.max(0, Math.round((utc(b) - utc(a)) / 86_400_000));
}

/** The server keys its days in UTC, so the window it is asked for has to be UTC as well. */
export function cloudWindow(range: UsageRange, now: number): { from: string; to: string; dates: string[] } {
  const days = rangeDays(range) ?? 90;
  const today = new Date(now);
  const dates = Array.from({ length: days }, (_, index) =>
    new Date(Date.UTC(today.getUTCFullYear(), today.getUTCMonth(), today.getUTCDate() - (days - 1 - index)))
      .toISOString().slice(0, 10));
  return { from: dates[0], to: dates[dates.length - 1], dates };
}

/** The server omits days without usage; the chart needs them as zeroes. */
export function fillCloudDays(dates: string[], days: CloudUsageDay[]): CloudUsageDay[] {
  const byDate = new Map(days.map((day) => [day.date, day]));
  return dates.map((date) => byDate.get(date) ?? { date, inputTokens: 0, outputTokens: 0, cachedTokens: 0, costUsd: 0 });
}

export function formatCount(value: number): string {
  if (value < 10_000) return Math.round(value).toLocaleString('en-US');
  const units: Array<[number, string]> = [[1e9, 'B'], [1e6, 'M'], [1e3, 'K']];
  for (const [size, suffix] of units) {
    // 999,950 rounds to 1000.0K, so it already belongs to the next unit.
    if (value >= size * 0.99995) return `${trimZero((value / size).toFixed(1))}${suffix}`;
  }
  return String(Math.round(value));
}

export function formatUsd(value: number): string {
  if (value === 0) return '$0';
  if (value < 0.0001) return '<$0.0001';
  if (value < 0.01) return `$${value.toFixed(4)}`;
  return `$${value.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
}

export function formatPercent(ratio: number): string {
  const percent = ratio * 100;
  // Never round a partial share up to a clean 100% (or down to 0%): the exception is what matters.
  if (percent > 99.9 && percent < 100) return '99.9%';
  if (percent > 0 && percent < 0.1) return '<0.1%';
  return `${trimZero(percent.toFixed(1))}%`;
}

export function formatDuration(ms: number): string {
  if (ms < 1000) return `${Math.max(0, Math.round(ms))}ms`;
  const seconds = ms / 1000;
  if (seconds < 59.95) return `${trimZero(seconds.toFixed(1))}s`;
  const whole = Math.round(seconds);
  if (whole < 3600) return `${Math.floor(whole / 60)}m ${whole % 60}s`;
  return `${Math.floor(whole / 3600)}h ${Math.floor((whole % 3600) / 60)}m`;
}

/** Axis ceiling and gridlines on round numbers (1, 2, 2.5 or 5 times a power of ten). */
export function axisTicks(max: number, integer: boolean): number[] {
  if (max <= 0) return integer ? [0, 1] : [0];
  const rough = max / 4;
  const power = 10 ** Math.floor(Math.log10(rough));
  let step = [1, 2, 2.5, 5, 10].map((factor) => factor * power).find((value) => value >= rough) ?? rough;
  if (integer) step = Math.max(1, Math.ceil(step));
  const count = Math.ceil(max / step - 1e-9);
  return Array.from({ length: count + 1 }, (_, index) => Number((index * step).toPrecision(12)));
}

function trimZero(text: string): string {
  return text.endsWith('.0') ? text.slice(0, -2) : text;
}

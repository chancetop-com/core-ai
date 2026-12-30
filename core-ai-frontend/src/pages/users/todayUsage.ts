import { formatCompact } from '../traces/traceViewModel';

export interface DailyLimitUsage {
  user_id?: string;
  cost_quota_usd?: number;
  /** Cost of today that no longer counts against the limit, because an admin reset the usage. */
  cost_usd_at_reset?: number;
  input_token_quota?: number;
  output_token_quota?: number;
  quota_consumed_input_tokens?: number;
  quota_consumed_output_tokens?: number;
}

export interface QuotaProgress {
  kind: 'cost' | 'input' | 'output';
  percent: number;
}

/** Cost of today by user id, from the same realtime analytics as the dashboard. */
export type TodayCosts = Map<string, number> | 'loading' | 'failed';

export type TodaySort = 'none' | 'descending' | 'ascending';

export const NEXT_TODAY_SORT: Record<TodaySort, TodaySort> = {
  none: 'descending',
  descending: 'ascending',
  ascending: 'none',
};

export const formatUsd = (usd: number) => `$${usd.toFixed(2)}`;

/** What counts against the spending limit, or null while the cost of today is unknown. */
export function spentOfLimit(user: DailyLimitUsage, costs: TodayCosts): number | null {
  if (!(costs instanceof Map)) return null;
  return Math.max(0, (costs.get(user.user_id || '') ?? 0) - (user.cost_usd_at_reset || 0));
}

export function hasTokenQuota(user: DailyLimitUsage): boolean {
  return !!user.input_token_quota || !!user.output_token_quota;
}

function percentOf(quota?: number, consumed?: number | null): number | null {
  if (!quota || quota <= 0 || consumed === null) return null;
  // Rounded down, so that 100% always means that the server refuses the next request.
  return Math.min(100, Math.floor(((consumed || 0) / quota) * 100));
}

/** The daily limit that is closest to being reached, or null for a user without one. */
export function quotaProgress(user: DailyLimitUsage, costs: TodayCosts): QuotaProgress | null {
  const candidates = [
    { kind: 'cost' as const, percent: percentOf(user.cost_quota_usd, spentOfLimit(user, costs)) },
    { kind: 'input' as const, percent: percentOf(user.input_token_quota, user.quota_consumed_input_tokens) },
    { kind: 'output' as const, percent: percentOf(user.output_token_quota, user.quota_consumed_output_tokens) },
  ];
  let closest: QuotaProgress | null = null;
  for (const { kind, percent } of candidates) {
    if (percent !== null && (closest === null || percent > closest.percent)) closest = { kind, percent };
  }
  return closest;
}

export function progressLabel(user: DailyLimitUsage, { kind, percent }: QuotaProgress): string {
  if (kind === 'cost') return percent >= 100 ? 'Limit reached' : `${percent}% of ${formatUsd(user.cost_quota_usd!)}`;
  if (percent >= 100) return `${kind === 'input' ? 'Input' : 'Output'} quota reached`;
  return `${percent}% of ${kind} quota`;
}

export function quotaDetail(user: DailyLimitUsage, costs: TodayCosts): string {
  const parts: string[] = [];
  if (user.cost_quota_usd) {
    const spent = spentOfLimit(user, costs);
    parts.push(`Spent ${spent === null ? 'unknown' : formatUsd(spent)} / ${formatUsd(user.cost_quota_usd)}`);
  }
  if (user.input_token_quota) {
    parts.push(`Input ${formatCompact(user.quota_consumed_input_tokens || 0)} / ${formatCompact(user.input_token_quota)} tokens`);
  }
  if (user.output_token_quota) {
    parts.push(`Output ${formatCompact(user.quota_consumed_output_tokens || 0)} / ${formatCompact(user.output_token_quota)} tokens`);
  }
  return parts.length > 0 ? parts.join(', ') : 'No daily limit';
}

export function sortByTodayCost<T extends { user_id?: string }>(users: T[], costs: TodayCosts, sort: TodaySort): T[] {
  if (sort === 'none' || !(costs instanceof Map)) return users;
  // A user without any call today ranks below one whose calls cost nothing.
  const cost = (user: T) => costs.get(user.user_id || '') ?? -1;
  const direction = sort === 'descending' ? -1 : 1;
  return [...users].sort((a, b) => direction * (cost(a) - cost(b)));
}

export const toM = (tokens?: number) => tokens != null ? String(Math.round((tokens / 1_000_000) * 1_000_000) / 1_000_000) : '';

function nonNegative(value: string): number {
  const n = Number(value.trim());
  return Number.isFinite(n) && n > 0 ? n : 0;
}

export const toTokens = (m: string) => Math.round(nonNegative(m) * 1_000_000);

export const toUsd = nonNegative;

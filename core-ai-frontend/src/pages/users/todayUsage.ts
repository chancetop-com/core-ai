import { formatCompact } from '../traces/traceViewModel';

export interface TokenQuotaUsage {
  input_token_quota?: number;
  output_token_quota?: number;
  quota_consumed_input_tokens?: number;
  quota_consumed_output_tokens?: number;
}

export interface QuotaProgress {
  kind: 'input' | 'output';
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

function percentOf(quota?: number, consumed?: number): number | null {
  if (!quota || quota <= 0) return null;
  // Rounded down, so that 100% always means that the server refuses the next request.
  return Math.min(100, Math.floor(((consumed || 0) / quota) * 100));
}

/** The daily quota that is closest to its limit, or null for a user without one. */
export function quotaProgress(user: TokenQuotaUsage): QuotaProgress | null {
  const input = percentOf(user.input_token_quota, user.quota_consumed_input_tokens);
  const output = percentOf(user.output_token_quota, user.quota_consumed_output_tokens);
  if (input === null && output === null) return null;
  return (output ?? -1) > (input ?? -1)
    ? { kind: 'output', percent: output! }
    : { kind: 'input', percent: input! };
}

export function quotaDetail(user: TokenQuotaUsage): string {
  const parts: string[] = [];
  if (user.input_token_quota) {
    parts.push(`Input ${formatCompact(user.quota_consumed_input_tokens || 0)} / ${formatCompact(user.input_token_quota)} tokens`);
  }
  if (user.output_token_quota) {
    parts.push(`Output ${formatCompact(user.quota_consumed_output_tokens || 0)} / ${formatCompact(user.output_token_quota)} tokens`);
  }
  return parts.length > 0 ? parts.join(', ') : 'No daily quota';
}

export function sortByTodayCost<T extends { user_id?: string }>(users: T[], costs: TodayCosts, sort: TodaySort): T[] {
  if (sort === 'none' || !(costs instanceof Map)) return users;
  // A user without any call today ranks below one whose calls cost nothing.
  const cost = (user: T) => costs.get(user.user_id || '') ?? -1;
  const direction = sort === 'descending' ? -1 : 1;
  return [...users].sort((a, b) => direction * (cost(a) - cost(b)));
}

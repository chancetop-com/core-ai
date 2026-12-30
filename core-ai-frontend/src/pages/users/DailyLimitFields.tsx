import { formatUsd, hasTokenQuota, spentOfLimit, toM, type DailyLimitUsage, type TodayCosts } from './todayUsage';

export interface DailyLimitDraft {
  costQuota: string;
  inputQuota: string;
  outputQuota: string;
}

function spendingHint(user: DailyLimitUsage, costs: TodayCosts): string {
  const limit = user.cost_quota_usd || 0;
  if (limit <= 0) return 'Unlimited — no daily limit configured';
  const spent = spentOfLimit(user, costs);
  if (spent === null) return `Limit ${formatUsd(limit)} · Cost of today ${costs === 'loading' ? 'loading…' : 'unavailable'}`;
  const since = user.cost_usd_at_reset ? ' since the reset' : '';
  return `Spent ${formatUsd(spent)}${since} · Remaining ${formatUsd(Math.max(0, limit - spent))} of ${formatUsd(limit)}`;
}

function tokenHint(quota?: number, consumed?: number): string {
  if (!quota) return 'Unlimited — no daily quota configured';
  return `Consumed: ${toM(consumed || 0)}M · Remaining: ${toM(Math.max(0, quota - (consumed || 0)))}M of ${toM(quota)}M`;
}

function LimitField({ id, label, hint, step, placeholder, value, onChange }: {
  id: string;
  label: string;
  hint: string;
  step: string;
  placeholder: string;
  value: string;
  onChange: (value: string) => void;
}) {
  return (
    <div>
      <label htmlFor={id} className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>{label}</label>
      <input
        id={id}
        type="number"
        min="0"
        step={step}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        placeholder={placeholder}
        className="w-full mt-1 px-3 py-2 rounded-lg text-sm border-0 outline-none"
        style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}
      />
      <div className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>{hint}</div>
    </div>
  );
}

/**
 * The daily spending limit. Token quotas are only offered for the API users that already have one: their business
 * systems set them through the API.
 */
export default function DailyLimitFields<T extends DailyLimitDraft>({ user, costs, draft, onChange }: {
  user: DailyLimitUsage;
  costs: TodayCosts;
  draft: T;
  onChange: (draft: T) => void;
}) {
  return (
    <>
      <LimitField id="daily-cost-limit" label="Daily spending limit (USD, 0 = unlimited)" step="0.5" placeholder="e.g. 5 = $5 per day"
        hint={spendingHint(user, costs)} value={draft.costQuota} onChange={costQuota => onChange({ ...draft, costQuota })} />
      {hasTokenQuota(user) && (
        <>
          <LimitField id="daily-input-quota" label="Daily input token quota (millions, 0 = unlimited)" step="0.1" placeholder="e.g. 1 = 1M input tokens"
            hint={tokenHint(user.input_token_quota, user.quota_consumed_input_tokens)}
            value={draft.inputQuota} onChange={inputQuota => onChange({ ...draft, inputQuota })} />
          <LimitField id="daily-output-quota" label="Daily output token quota (millions, 0 = unlimited)" step="0.1" placeholder="e.g. 1 = 1M output tokens"
            hint={tokenHint(user.output_token_quota, user.quota_consumed_output_tokens)}
            value={draft.outputQuota} onChange={outputQuota => onChange({ ...draft, outputQuota })} />
        </>
      )}
    </>
  );
}

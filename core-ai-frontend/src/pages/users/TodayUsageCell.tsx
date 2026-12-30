import { formatCostUsd } from '../traces/traceViewModel';
import { quotaDetail, quotaProgress, type TodayCosts, type TokenQuotaUsage } from './todayUsage';

const WARNING_PERCENT = 80;

// Not the primary color: seasonal themes turn it red, which would look like a reached quota.
function barColor(percent: number) {
  if (percent >= 100) return 'var(--color-error)';
  return percent >= WARNING_PERCENT ? 'var(--color-warning)' : 'var(--color-info)';
}

function TodayCost({ costs, userId }: { costs: TodayCosts; userId?: string }) {
  if (costs === 'loading') return <span style={{ color: 'var(--color-text-muted)' }}>…</span>;
  if (costs === 'failed') return <span style={{ color: 'var(--color-text-muted)' }}>Unavailable</span>;
  const cost = costs.get(userId || '');
  if (cost === undefined) return <span style={{ color: 'var(--color-text-muted)' }}>–</span>;
  return <span className="font-medium tabular-nums">{cost > 0 ? formatCostUsd(cost) : '$0.00'}</span>;
}

export default function TodayUsageCell({ user, costs }: {
  user: TokenQuotaUsage & { user_id?: string };
  costs: TodayCosts;
}) {
  const progress = quotaProgress(user);
  const reached = progress !== null && progress.percent >= 100;

  return (
    <div className="min-w-44" title={quotaDetail(user)}>
      <div className="flex items-baseline justify-between gap-3 whitespace-nowrap">
        <TodayCost costs={costs} userId={user.user_id} />
        {progress && (
          <span className="text-xs" style={{ color: reached ? 'var(--color-error)' : 'var(--color-text-secondary)' }}>
            {reached
              ? `${progress.kind === 'input' ? 'Input' : 'Output'} quota reached`
              : `${progress.percent}% of ${progress.kind} quota`}
          </span>
        )}
      </div>
      {progress && (
        <div role="progressbar" aria-label={`Daily ${progress.kind} token quota`}
          aria-valuemin={0} aria-valuemax={100} aria-valuenow={progress.percent}
          className="mt-1.5 h-1 rounded-full overflow-hidden" style={{ background: 'var(--color-bg-tertiary)' }}>
          <div className="h-full rounded-full"
            style={{ width: `${progress.percent}%`, background: barColor(progress.percent) }} />
        </div>
      )}
    </div>
  );
}

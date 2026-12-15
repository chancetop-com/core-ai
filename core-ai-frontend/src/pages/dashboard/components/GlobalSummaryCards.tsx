import { type ReactNode } from 'react';
import { ArrowDownRight, ArrowUpRight, Minus } from 'lucide-react';
import { formatCostUsd, formatCompact } from '../../traces/traceViewModel';
import type { AnalyticsGlobal } from '../../../api/client';

interface GlobalSummaryCardsProps {
  summary?: AnalyticsGlobal;
}

export default function GlobalSummaryCards({ summary }: GlobalSummaryCardsProps) {
  if (!summary) {
    return (
      <div className="dashboard-metrics" role="status" aria-label="Loading analytics">
        {Array.from({ length: 5 }, (_, i) => (
          <div key={i} className="dashboard-metric motion-safe:animate-pulse">
            <div className="h-4 w-20 rounded bg-[var(--color-bg-tertiary)]" />
            <div className="mt-4 h-7 w-24 rounded bg-[var(--color-bg-tertiary)]" />
          </div>
        ))}
      </div>
    );
  }
  const prevTokens = summary.prevTotalTokens;
  const prevCost = summary.prevTotalCostUsd;
  const tokenTrend = prevTokens != null && prevTokens > 0
    ? ((summary.totalTokens - prevTokens) / prevTokens) * 100 : null;
  const costTrend = prevCost != null && prevCost > 0
    ? ((summary.totalCostUsd - prevCost) / prevCost) * 100 : null;

  return (
    <div className="dashboard-metrics">
      <Card label="Total Calls" value={formatCompact(summary.totalCalls)}
        icon={<span className="text-sm font-bold">#</span>}
        tone="primary"
        sub={`${formatCompact(summary.totalCalls)} requests`} />
      <Card label="Total Tokens" value={formatCompact(summary.totalTokens)}
        icon={<span className="text-sm font-bold">T</span>}
        tone="info"
        sub={[
          `${formatCompact(summary.totalInputTokens)} in / ${formatCompact(summary.totalOutputTokens)} out`,
          summary.totalCachedTokens > 0 ? `${formatCompact(summary.totalCachedTokens)} cached` : null,
        ].filter(Boolean).join(' · ')}
        compact={`${formatCompact(summary.totalCachedTokens)} cached`}
        trend={tokenTrend} />
      <Card label="Total Cost" value={formatCostUsd(summary.totalCostUsd)}
        icon={<span className="text-sm font-bold">$</span>}
        tone="warning"
        sub={summary.totalCalls > 0
          ? `${formatCostUsd(summary.avgCostPerCall)} / call`
          : 'no calls'}
        trend={costTrend} />
      <Card label="Avg Tokens" value={formatCompact(Math.round(summary.avgTokensPerCall))}
        icon={<span className="text-sm font-bold">&mu;</span>}
        tone="teal"
        compact={`Max ${formatCompact(summary.maxTokensPerCall)}`}
        sub={`max ${formatCompact(summary.maxTokensPerCall)} / p90 ${formatCompact(Math.round(summary.p90TokensPerCall))}`} />
      <Card label="P90 Per Call" value={formatCompact(Math.round(summary.p90TokensPerCall))}
        icon={<span className="text-sm font-bold">P90</span>}
        tone="success"
        compact={`Avg ${formatCompact(Math.round(summary.avgTokensPerCall))}`}
        sub={`avg ${formatCompact(Math.round(summary.avgTokensPerCall))} / max ${formatCompact(summary.maxTokensPerCall)}`} />
    </div>
  );
}

function Card({ label, value, icon, tone, sub, compact, trend }: {
  label: string;
  value: string;
  icon: ReactNode;
  tone: 'primary' | 'info' | 'warning' | 'teal' | 'success';
  sub: string;
  compact?: string;
  trend?: number | null;
}) {
  const color = cardColor(tone);
  return (
    <div className="dashboard-metric">
      <div className="dashboard-metric-heading flex items-center justify-between gap-1">
        <span className="text-xs font-semibold" style={{ color: 'var(--color-text-secondary)' }}>{label}</span>
        {trend != null ? (
          <span className="inline-flex items-center gap-0.5 font-semibold shrink-0 text-xs"
            style={{ color: trend > 0 ? 'var(--color-error)' : trend < 0 ? 'var(--color-success)' : 'var(--color-text-secondary)' }}>
            {trend > 0 ? <ArrowUpRight size={12} /> : trend < 0 ? <ArrowDownRight size={12} /> : <Minus size={12} />}
            {Math.abs(trend).toFixed(1)}%
          </span>
        ) : (
          <span aria-hidden="true" className="dashboard-metric-icon" style={{ background: `${color}18`, color }}>
            {icon}
          </span>
        )}
      </div>
      <div className="dashboard-metric-value" style={{ color: `color-mix(in srgb, ${color} 70%, var(--color-text))` }}>{value}</div>
      <div className="flex mt-1.5 text-xs">
        <span className="dashboard-metric-caption" data-wide={tone === 'info'} title={sub}>
          {compact ? <><span>{compact}</span><span>{sub}</span></> : sub}
        </span>
      </div>
    </div>
  );
}

function cardColor(tone: string): string {
  switch (tone) {
    case 'primary': return '#6366f1';
    case 'info': return '#3b82f6';
    case 'warning': return '#d97706';
    case 'teal': return '#0891b2';
    case 'success': return '#16a34a';
    default: return '#6366f1';
  }
}

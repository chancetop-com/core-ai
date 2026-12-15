import { Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { sourceColors } from '../../traces/colors';
import { formatCompact, formatTokenCount } from '../../traces/traceViewModel';
import type { AnalyticsDimension, AnalyticsMode, TrendPoint } from '../../../api/client';
import { compareTrendTime, formatTrendTime } from './trendTime';

interface DimensionTrendChartProps {
  mode: AnalyticsMode;
  dimension: AnalyticsDimension;
  trends: Map<string, TrendPoint[]>;
  loading: boolean;
}

const COLORS = [
  '#6366f1', '#3b82f6', '#22c55e', '#f59e0b', '#ec4899',
  '#14b8a6', '#f97316', '#a855f7', '#06b6d4', '#10b981',
];

export default function DimensionTrendChart({ mode, dimension, trends, loading }: DimensionTrendChartProps) {
  if (loading) {
    return (
      <div className="py-8 text-center text-sm animate-pulse" style={{ color: 'var(--color-text-secondary)' }}>
        Loading trends...
      </div>
    );
  }

  const entries = Array.from(trends.entries()).slice(0, 10);
  const timeline = new Map<string, number[]>();
  entries.forEach(([, points], index) => {
    for (const point of points) {
      const values = timeline.get(point.timestamp) ?? [];
      values[index] = (point.inputTokens ?? 0) + (point.outputTokens ?? 0);
      timeline.set(point.timestamp, values);
    }
  });

  const chartData = Array.from(timeline, ([timestamp, values]) => ({ timestamp, values }))
    .sort(compareTrendTime);

  if (chartData.length === 0) return null;

  return (
    <div style={{ background: 'var(--color-bg-secondary)' }}>
      <div className="flex items-center gap-4 px-4 pt-3 pb-1 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
        {entries.map(([key], i) => (
          <Legend key={key} color={dimension === 'source' ? sourceColors(key).color : COLORS[i % COLORS.length]} label={key} />
        ))}
      </div>
      <ResponsiveContainer width="100%" height={200}>
        <LineChart data={chartData} margin={{ top: 4, right: 12, left: 0, bottom: 0 }}>
          <XAxis dataKey="timestamp" axisLine={false} tickLine={false}
            tick={{ fontSize: 10, fill: 'var(--color-text-secondary)' }}
            tickFormatter={ts => formatTrendTime(ts, mode, 'tick')}
            interval="preserveStartEnd" />
          <YAxis axisLine={false} tickLine={false}
            tick={{ fontSize: 10, fill: 'var(--color-text-secondary)' }}
            tickFormatter={formatCompact} width={60} />
          <Tooltip
            labelFormatter={ts => formatTrendTime(String(ts), mode, 'tooltip')}
            formatter={value => formatTokenCount(Number(value))}
            contentStyle={{
              background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)',
              borderRadius: 8, fontSize: 11,
            }} />
          {entries.map(([key], i) => (
            <Line key={key} type="monotone" dataKey={`values[${i}]`} name={key}
              stroke={dimension === 'source' ? sourceColors(key).color : COLORS[i % COLORS.length]}
              strokeWidth={1.5} dot={false} />
          ))}
        </LineChart>
      </ResponsiveContainer>
    </div>
  );
}

function Legend({ color, label }: { color: string; label: string }) {
  return (
    <span className="inline-flex items-center gap-1.5">
      <span className="w-2.5 h-2.5 rounded-sm" style={{ background: color }} />
      {label}
    </span>
  );
}

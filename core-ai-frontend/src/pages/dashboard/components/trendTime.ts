import type { AnalyticsMode, TrendPoint } from '../../../api/client';

const localTime = new Intl.DateTimeFormat(undefined, { hour: '2-digit', minute: '2-digit' });
const localDateTime = new Intl.DateTimeFormat(undefined, {
  year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', timeZoneName: 'short',
});

export function compareTrendTime(a: Pick<TrendPoint, 'timestamp'>, b: Pick<TrendPoint, 'timestamp'>) {
  return Date.parse(a.timestamp) - Date.parse(b.timestamp);
}

export function formatTrendTime(timestamp: string, mode: AnalyticsMode, display: 'tick' | 'tooltip') {
  const date = new Date(timestamp);
  if (Number.isNaN(date.getTime())) return timestamp;
  if (mode === 'history') {
    return display === 'tick'
      ? `${date.getUTCMonth() + 1}/${date.getUTCDate()}`
      : `${date.toISOString().slice(0, 10)} UTC`;
  }
  return (display === 'tick' ? localTime : localDateTime).format(date);
}

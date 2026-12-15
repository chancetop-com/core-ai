import { RefreshCw } from 'lucide-react';
import { MONITOR_RANGES, REFRESH_SECONDS, type MonitorProps } from './useMonitorData';

interface MonitorToolbarProps extends MonitorProps {
  bucket: number;
  loading: boolean;
  updatedAt?: Date;
  error?: string;
  refresh: () => void;
}

export default function MonitorToolbar({
  hours, onHoursChange, bucket, loading, updatedAt, error, refresh,
}: MonitorToolbarProps) {
  return (
    <>
      <div className="dashboard-toolbar">
        <div className="dashboard-segment" role="group" aria-label="Time range">
          {MONITOR_RANGES.map(range => (
            <button
              key={range.hours}
              type="button"
              aria-pressed={hours === range.hours}
              onClick={() => onHoursChange(range.hours)}
            >
              {range.label}
            </button>
          ))}
        </div>
        <div className="dashboard-refresh">
          <span className="dashboard-refresh-info text-xs" style={{ color: 'var(--color-text-secondary)' }}>
            {updatedAt && `Updated ${updatedAt.toTimeString().slice(0, 8)} · `}
            bucket {bucket}m · auto refresh {REFRESH_SECONDS}s
          </span>
          <button
            type="button"
            className="dashboard-refresh-button"
            aria-label="Refresh"
            aria-busy={loading}
            disabled={loading}
            onClick={refresh}
          >
            <RefreshCw size={16} aria-hidden="true" />
            Refresh
          </button>
        </div>
      </div>
      {error && <div role="alert" className="dashboard-error">{error}</div>}
    </>
  );
}

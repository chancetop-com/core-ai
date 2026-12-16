import { useEffect, useRef, useState, type MouseEvent, type RefObject } from 'react';
import { CalendarDays, History, Radio, RefreshCw } from 'lucide-react';
import type { AnalyticsMode } from '../../../api/client';

const PRESETS = [
  { range: '1d', label: 'Yesterday' },
  { range: '7d', label: '7 days' },
  { range: '30d', label: '30 days' },
] as const;

type Period = { range: typeof PRESETS[number]['range'] } | { range: 'custom'; from: string; to: string };

export interface AnalyticsFilter {
  mode: AnalyticsMode;
  period: Period;
}

interface ModeTimeSelectorProps {
  filter: AnalyticsFilter;
  from: string;
  to: string;
  latest: string;
  onChange: (filter: AnalyticsFilter) => void;
  loading: boolean;
}

const dateFormat = new Intl.DateTimeFormat('en-US', { timeZone: 'UTC', month: 'short', day: 'numeric', year: 'numeric' });

export default function ModeTimeSelector({ filter, from, to, latest, onChange, loading }: ModeTimeSelectorProps) {
  const { mode, period } = filter;
  const [editing, setEditing] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);

  function changeMode(next: AnalyticsMode) {
    if (next === mode) return;
    setEditing(false);
    onChange({ ...filter, mode: next });
  }

  function closePicker() {
    setEditing(false);
    trigger.current?.focus();
  }

  return (
    <div className="dashboard-toolbar">
      <div className="dashboard-segment" role="group" aria-label="Data source">
        <button type="button" aria-pressed={mode === 'history'} onClick={() => changeMode('history')}>
          <History size={15} aria-hidden="true" />History
        </button>
        <button type="button" aria-pressed={mode === 'realtime'} onClick={() => changeMode('realtime')}>
          <Radio size={15} aria-hidden="true" />Real-time
        </button>
      </div>
      {mode === 'history' ? (
        <>
          <div className="dashboard-segment dashboard-presets" role="group" aria-label="History range">
            {PRESETS.map(({ range, label }) => (
              <button type="button" key={range} aria-pressed={period.range === range}
                onClick={() => {
                  setEditing(false);
                  if (period.range !== range) onChange({ mode, period: { range } });
                }}>
                {label}
              </button>
            ))}
            <button ref={trigger} type="button" aria-pressed={period.range === 'custom'}
              aria-haspopup="dialog" aria-expanded={editing} onClick={() => setEditing(!editing)}>
              <CalendarDays size={14} aria-hidden="true" />Custom
            </button>
            {editing && (
              <DatePicker from={from} to={to} latest={latest} trigger={trigger} onCancel={closePicker}
                onDismiss={() => setEditing(false)}
                onApply={(start, end) => {
                  closePicker();
                  onChange({ mode, period: { range: 'custom', from: start, to: end } });
                }} />
            )}
          </div>
          <span className="dashboard-dates" data-custom={period.range === 'custom'}>
            {dateFormat.formatRange(new Date(from), new Date(to))} UTC
          </span>
        </>
      ) : (
        <div className="dashboard-refresh">
          <span>Today (UTC)</span>
          <button type="button" className="dashboard-refresh-button" aria-busy={loading} disabled={loading}
            onClick={() => onChange({ ...filter })}>
            <RefreshCw size={15} aria-hidden="true" />Refresh
          </button>
        </div>
      )}
    </div>
  );
}

function showCalendar(event: MouseEvent<HTMLInputElement>) {
  try {
    event.currentTarget.showPicker?.();
  } catch {
    event.currentTarget.focus();
  }
}

function DatePicker({ from, to, latest, trigger, onCancel, onDismiss, onApply }: {
  from: string;
  to: string;
  latest: string;
  trigger: RefObject<HTMLButtonElement | null>;
  onCancel: () => void;
  onDismiss: () => void;
  onApply: (start: string, end: string) => void;
}) {
  const form = useRef<HTMLFormElement>(null);
  const [start, setStart] = useState(from);
  const [end, setEnd] = useState(to);
  const error = start.length !== 10 || end.length !== 10 ? 'Select both dates.'
    : start > end ? 'Start date must be on or before end date.'
      : end > latest ? 'History ends yesterday (UTC).' : '';

  useEffect(() => {
    function dismiss(event: Event) {
      const target = event.target as Node;
      if (!form.current?.contains(target) && !trigger.current?.contains(target)) onDismiss();
    }
    document.addEventListener('pointerdown', dismiss);
    document.addEventListener('focusin', dismiss);
    return () => {
      document.removeEventListener('pointerdown', dismiss);
      document.removeEventListener('focusin', dismiss);
    };
  }, [onDismiss, trigger]);

  return (
    <form ref={form} role="dialog" aria-label="Custom date range" className="dashboard-picker" noValidate
      onKeyDown={event => { if (event.key === 'Escape') onCancel(); }}
      onSubmit={event => {
        event.preventDefault();
        if (!error) onApply(start, end);
      }}>
      <div className="flex justify-between items-center">
        <strong>Custom date range</strong>
        <span className="text-xs">UTC</span>
      </div>
      <div className="flex flex-wrap gap-2">
        <label>Start date
          <input autoFocus type="date" required value={start} max={end && end < latest ? end : latest}
            onClick={showCalendar} onChange={event => setStart(event.target.value)} />
        </label>
        <label>End date
          <input type="date" required value={end} min={start} max={latest}
            onClick={showCalendar} onChange={event => setEnd(event.target.value)} />
        </label>
      </div>
      {error && <div role="alert">{error}</div>}
      <div className="flex justify-end gap-2">
        <button type="button" onClick={onCancel}>Cancel</button>
        <button type="submit" disabled={!!error}>Apply</button>
      </div>
    </form>
  );
}

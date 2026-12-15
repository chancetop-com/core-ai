import { useEffect, useState } from 'react';

export const MONITOR_RANGES = [
  { hours: 1, label: '1h', runtimeBucket: 5, llmBucket: 1 },
  { hours: 6, label: '6h', runtimeBucket: 15, llmBucket: 5 },
  { hours: 24, label: '24h', runtimeBucket: 60, llmBucket: 15 },
  { hours: 168, label: '7d', runtimeBucket: 360, llmBucket: 60 },
];

export const REFRESH_SECONDS = 60;

export type MonitorRange = typeof MONITOR_RANGES[number];

export interface MonitorProps {
  hours: number;
  onHoursChange: (hours: number) => void;
}

interface MonitorState<T> {
  range: MonitorRange;
  loading: boolean;
  data?: T;
  updatedAt?: Date;
  error?: string;
}

export function useMonitorData<T>(hours: number, fetchData: (range: MonitorRange) => Promise<T>, fallbackError: string) {
  const range = MONITOR_RANGES.find(option => option.hours === hours) ?? MONITOR_RANGES[1];
  const [state, setState] = useState<MonitorState<T>>({ range, loading: true });
  if (state.range !== range) {
    setState({ range, loading: true });
  }

  function refresh() {
    setState(previous => ({ ...previous, loading: true, error: undefined }));
  }

  useEffect(() => {
    if (!state.loading) {
      const timer = window.setTimeout(refresh, REFRESH_SECONDS * 1000);
      return () => window.clearTimeout(timer);
    }

    let cancelled = false;
    const timeout = window.setTimeout(() => {
      cancelled = true;
      setState(previous => ({ ...previous, loading: false, error: 'Request timed out. Try refreshing.' }));
    }, REFRESH_SECONDS * 1000);
    async function load() {
      try {
        const data = await fetchData(range);
        if (!cancelled) setState({ range, loading: false, data, updatedAt: new Date() });
      } catch (cause) {
        if (cancelled) return;
        const error = cause instanceof Error && cause.message ? cause.message : fallbackError;
        setState(previous => ({ ...previous, loading: false, error }));
      } finally {
        window.clearTimeout(timeout);
      }
    }

    void load();
    return () => {
      cancelled = true;
      window.clearTimeout(timeout);
    };
  }, [state.loading, range, fetchData, fallbackError]);

  return { ...state, refresh };
}

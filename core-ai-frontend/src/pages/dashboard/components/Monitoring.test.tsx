import { useState } from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { api, type LlmMetrics, type RuntimeSeries } from '../../../api/client';
import LlmOps from './LlmOps';
import RuntimeWatermarks from './RuntimeWatermarks';

vi.mock('recharts', async importOriginal => ({
  ...await importOriginal<typeof import('recharts')>(),
  ResponsiveContainer: () => null,
}));

function Monitor({ View }: { View: typeof LlmOps }) {
  const [hours, setHours] = useState(6);
  return <View hours={hours} onHoursChange={setHours} />;
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: Error) => void;
  const promise = new Promise<T>((res, rej) => { resolve = res; reject = rej; });
  return { promise, resolve, reject };
}

function button(name: string) {
  return screen.getByRole('button', { name });
}

function metrics(windowMinutes: number, bucketMinutes: number): LlmMetrics {
  return { windowMinutes, bucketMinutes, models: [], points: [] };
}

describe('Dashboard monitoring', () => {
  it('clears the old Runtime snapshot immediately and ignores a late 7d response after switching to 1h', async () => {
    const week = deferred<RuntimeSeries>();
    const hour = deferred<RuntimeSeries>();
    vi.spyOn(api.runtime, 'pods')
      .mockResolvedValueOnce({ pods: [{ pod: 'initial' }] })
      .mockResolvedValueOnce({ pods: [{ pod: 'late' }] })
      .mockResolvedValueOnce({ pods: [{ pod: 'latest' }] });
    const series = vi.spyOn(api.runtime, 'series')
      .mockResolvedValueOnce({})
      .mockReturnValueOnce(week.promise)
      .mockReturnValueOnce(hour.promise);

    render(<Monitor View={RuntimeWatermarks} />);
    await screen.findByText('initial');
    fireEvent.click(button('7d'));
    expect(screen.queryByText('initial')).toBeNull();
    fireEvent.click(button('1h'));
    expect(series.mock.calls).toEqual([[6, 15], [168, 360], [1, 5]]);
    expect(button('1h').getAttribute('aria-pressed')).toBe('true');
    expect(screen.queryByText(/Updated/)).toBeNull();

    await act(async () => hour.resolve({}));
    expect(screen.getByText('latest')).toBeTruthy();
    await act(async () => week.resolve({}));
    expect(screen.queryByText('late')).toBeNull();
    expect(screen.getByText('latest')).toBeTruthy();
  });

  it('allows switching LLM windows during loading and keeps obsolete errors and results out of the 1h view', async () => {
    const initial = deferred<LlmMetrics>();
    const week = deferred<LlmMetrics>();
    const load = vi.spyOn(api.adminAnalytics, 'llmMetrics')
      .mockReturnValueOnce(initial.promise)
      .mockReturnValueOnce(week.promise)
      .mockResolvedValueOnce(metrics(60, 1));

    render(<Monitor View={LlmOps} />);
    expect(screen.getByRole('group', { name: 'Time range' })).toBeTruthy();
    fireEvent.click(button('7d'));
    fireEvent.click(button('1h'));
    expect(load.mock.calls).toEqual([
      [{ minutes: 360, bucketMinutes: 5 }],
      [{ minutes: 10080, bucketMinutes: 60 }],
      [{ minutes: 60, bucketMinutes: 1 }],
    ]);
    await screen.findByText('Requests');
    await act(async () => week.resolve(metrics(10080, 60)));
    await act(async () => initial.reject(new Error('old request failed')));
    expect(screen.getByText(/bucket 1m/)).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('shows a retryable error instead of empty metrics and retains only same-range data on failed refresh', async () => {
    const retry = deferred<LlmMetrics>();
    vi.spyOn(api.adminAnalytics, 'llmMetrics')
      .mockRejectedValueOnce(new Error('initial error'))
      .mockReturnValueOnce(retry.promise)
      .mockRejectedValueOnce(new Error('refresh error'))
      .mockRejectedValueOnce(new Error('day error'));

    render(<Monitor View={LlmOps} />);
    await screen.findByText('initial error');
    expect(screen.queryByText('Requests')).toBeNull();
    fireEvent.click(button('Refresh'));
    expect(button('Refresh').getAttribute('aria-busy')).toBe('true');
    expect(screen.queryByRole('alert')).toBeNull();
    await act(async () => retry.resolve(metrics(360, 5)));
    expect(button('Refresh').getAttribute('aria-busy')).toBe('false');
    expect(screen.getByText(/Updated \d\d:\d\d:\d\d/)).toBeTruthy();
    fireEvent.click(button('Refresh'));
    await screen.findByText('refresh error');
    expect(screen.getByText('Requests')).toBeTruthy();

    fireEvent.click(button('24h'));
    expect(screen.queryByText('Requests')).toBeNull();
    expect(screen.queryByText('refresh error')).toBeNull();
    await screen.findByText('day error');
    expect(screen.queryByText(/Updated/)).toBeNull();
  });

  it('ignores an obsolete manual refresh even after returning to the same window', async () => {
    const refresh = deferred<LlmMetrics>();
    const latest = deferred<LlmMetrics>();
    const load = vi.spyOn(api.adminAnalytics, 'llmMetrics')
      .mockResolvedValueOnce(metrics(360, 5))
      .mockReturnValueOnce(refresh.promise)
      .mockResolvedValueOnce(metrics(1440, 15))
      .mockReturnValueOnce(latest.promise);

    render(<Monitor View={LlmOps} />);
    await screen.findByText('Requests');
    fireEvent.click(button('Refresh'));
    fireEvent.click(button('24h'));
    fireEvent.click(button('6h'));
    expect(load).toHaveBeenNthCalledWith(3, { minutes: 1440, bucketMinutes: 15 });
    expect(load).toHaveBeenLastCalledWith({ minutes: 360, bucketMinutes: 5 });
    await act(async () => refresh.resolve(metrics(360, 5)));
    expect(button('Refresh').getAttribute('aria-busy')).toBe('true');
    expect(screen.queryByText('Requests')).toBeNull();

    await act(async () => latest.resolve(metrics(360, 5)));
    expect(screen.getByText('Requests')).toBeTruthy();
    expect(button('Refresh').getAttribute('aria-busy')).toBe('false');
  });

  it('lets the user retry a stalled monitor request and ignores its late result', async () => {
    vi.useFakeTimers();
    const delayed = deferred<LlmMetrics>();
    vi.spyOn(api.adminAnalytics, 'llmMetrics')
      .mockReturnValueOnce(delayed.promise)
      .mockResolvedValueOnce(metrics(360, 5));
    render(<Monitor View={LlmOps} />);
    await act(async () => vi.advanceTimersByTimeAsync(60000));
    expect(screen.getByRole('alert').textContent).toContain('timed out');
    expect(button('Refresh').hasAttribute('disabled')).toBe(false);
    fireEvent.click(button('Refresh'));
    await act(async () => vi.advanceTimersByTimeAsync(0));
    await act(async () => delayed.reject(new Error('obsolete')));
    expect(screen.getByText('Requests')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('avoids overlapping manual and automatic loads and stops polling on unmount', async () => {
    vi.useFakeTimers();
    const poll = deferred<RuntimeSeries>();
    vi.spyOn(api.runtime, 'pods').mockResolvedValue({ pods: [{ pod: 'pod-1' }] });
    const series = vi.spyOn(api.runtime, 'series')
      .mockResolvedValueOnce({})
      .mockReturnValueOnce(poll.promise)
      .mockResolvedValue({});
    const view = render(<Monitor View={RuntimeWatermarks} />);
    await act(async () => vi.advanceTimersByTimeAsync(0));
    await act(async () => vi.advanceTimersByTimeAsync(60000));
    expect(series).toHaveBeenCalledTimes(2);
    expect(button('Refresh').hasAttribute('disabled')).toBe(true);
    expect(screen.getByText('pod-1')).toBeTruthy();
    fireEvent.click(button('Refresh'));
    await act(async () => vi.advanceTimersByTimeAsync(60000));
    expect(series).toHaveBeenCalledTimes(2);

    fireEvent.click(button('24h'));
    await act(async () => poll.reject(new Error('stale poll')));
    expect(series).toHaveBeenLastCalledWith(24, 60);
    expect(screen.queryByRole('alert')).toBeNull();
    view.unmount();
    await act(async () => vi.advanceTimersByTimeAsync(120000));
    expect(series).toHaveBeenCalledTimes(3);
  });
});

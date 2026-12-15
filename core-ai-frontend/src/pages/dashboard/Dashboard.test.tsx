import { act, fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, type AnalyticsGlobal } from '../../api/client';
import Dashboard from './Dashboard';

vi.mock('recharts', async importOriginal => ({
  ...await importOriginal<typeof import('recharts')>(),
  ResponsiveContainer: () => null,
}));

function summary(totalCalls: number): AnalyticsGlobal {
  return {
    totalCalls, totalTokens: 3000, totalInputTokens: 2400, totalOutputTokens: 600,
    totalCostUsd: 2, totalCachedTokens: 0, avgTokensPerCall: 100, avgCostPerCall: 0.01,
    maxTokensPerCall: 1000, maxCostPerCall: 1, p90TokensPerCall: 200,
    prevTotalTokens: null, prevTotalCostUsd: null,
  };
}

function button(name: string) {
  return screen.getByRole('button', { name });
}

function tab(name: string) {
  return screen.getByRole('tab', { name });
}

beforeEach(() => {
  vi.spyOn(api.adminAnalytics, 'global').mockResolvedValue(summary(38));
  vi.spyOn(api.adminAnalytics, 'trend').mockResolvedValue([]);
  vi.spyOn(api.adminAnalytics, 'bySource').mockResolvedValue({ items: [], totals: summary(38) });
  vi.spyOn(api.adminAnalytics, 'byAgent').mockResolvedValue({ items: [], totals: summary(38) });
  vi.spyOn(api.runtime, 'pods').mockResolvedValue({ pods: [] });
  vi.spyOn(api.runtime, 'series').mockResolvedValue({ points: [] });
  vi.spyOn(api.adminAnalytics, 'llmMetrics').mockImplementation(async ({ minutes, bucketMinutes }) => ({
    windowMinutes: minutes!, bucketMinutes: bucketMinutes!, points: [], models: [],
  }));
});

describe('Dashboard view and time controls', () => {
  it('preserves the selected window independently in each view and supports arrow keys', async () => {
    render(<Dashboard />);
    await screen.findByText('38 requests');
    const analytics = tab('Analytics');
    fireEvent.click(button('30 days'));
    fireEvent.click(button('Agent'));
    fireEvent.keyDown(analytics, { key: 'ArrowRight' });
    expect(document.activeElement).toBe(tab('Runtime'));
    expect(screen.queryByRole('button', { name: 'History' })).toBeNull();
    fireEvent.click(button('1h'));
    fireEvent.keyDown(tab('Runtime'), { key: 'End' });
    expect(document.activeElement).toBe(tab('LLM Ops'));
    expect(button('6h').getAttribute('aria-pressed')).toBe('true');
    fireEvent.click(button('24h'));
    fireEvent.click(tab('Runtime'));
    expect(button('1h').getAttribute('aria-pressed')).toBe('true');
    expect(api.runtime.series).toHaveBeenLastCalledWith(1, 5);
    fireEvent.click(analytics);
    expect(tab('Analytics')).toBe(analytics);
    expect(button('30 days').getAttribute('aria-pressed')).toBe('true');
    expect(api.adminAnalytics.byAgent).toHaveBeenLastCalledWith(expect.objectContaining({ range: '30d' }));
    fireEvent.keyDown(analytics, { key: 'ArrowLeft' });
    expect(button('24h').getAttribute('aria-pressed')).toBe('true');
    await screen.findByText('Requests');
  });

  it('drops stale summaries and never sends historical bounds to real-time queries', async () => {
    let finish!: (data: AnalyticsGlobal) => void;
    const delayed = new Promise<AnalyticsGlobal>(resolve => { finish = resolve; });
    vi.mocked(api.adminAnalytics.global)
      .mockResolvedValueOnce(summary(38))
      .mockReturnValueOnce(delayed)
      .mockResolvedValueOnce(summary(41));
    render(<Dashboard />);
    await screen.findByText('38 requests');
    fireEvent.click(button('30 days'));
    expect(screen.queryByText('38 requests')).toBeNull();
    fireEvent.click(button('Real-time'));
    expect(api.adminAnalytics.global).toHaveBeenLastCalledWith({ mode: 'realtime' });
    expect(api.adminAnalytics.trend).toHaveBeenLastCalledWith({ mode: 'realtime' });
    await screen.findByText('41 requests');
    await act(async () => finish(summary(999)));
    expect(screen.getByText('41 requests')).toBeTruthy();
    fireEvent.click(button('Refresh'));
    await screen.findByText('38 requests');
    fireEvent.click(button('History'));
    expect(button('30 days').getAttribute('aria-pressed')).toBe('true');
    await screen.findByText('38 requests');
  });

  it('validates UTC dates before applying and restores the last valid period on dismissal', async () => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-12-15T20:30:00Z'));
    render(<Dashboard />);
    await screen.findByText('38 requests');
    fireEvent.click(button('Custom'));
    const start = screen.getByLabelText('Start date') as HTMLInputElement;
    const end = screen.getByLabelText('End date') as HTMLInputElement;
    expect([start.value, end.value]).toEqual(['2026-12-08', '2026-12-14']);
    fireEvent.change(start, { target: { value: '2026-12-15' } });
    expect(screen.getByRole('alert').textContent).toMatch(/before end date/);
    expect(button('Apply').hasAttribute('disabled')).toBe(true);
    fireEvent.change(start, { target: { value: '' } });
    expect(button('Apply').hasAttribute('disabled')).toBe(true);
    fireEvent.change(start, { target: { value: '2026-12-14' } });
    fireEvent.change(end, { target: { value: '2026-12-15' } });
    expect(button('Apply').hasAttribute('disabled')).toBe(true);
    fireEvent.change(end, { target: { value: '2026-12-14' } });
    expect(api.adminAnalytics.global).toHaveBeenCalledTimes(1);
    fireEvent.click(button('Apply'));
    expect(api.adminAnalytics.global).toHaveBeenLastCalledWith({
      mode: 'history', from: '2026-12-14', to: '2026-12-14',
    });
    fireEvent.click(button('Custom'));
    fireEvent.change(screen.getByLabelText('Start date'), { target: { value: '2026-12-11' } });
    fireEvent.keyDown(screen.getByLabelText('Start date'), { key: 'Escape' });
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(document.activeElement).toBe(button('Custom'));
    fireEvent.click(button('Custom'));
    expect((screen.getByLabelText('Start date') as HTMLInputElement).value).toBe('2026-12-14');
    fireEvent.click(button('Cancel'));
    expect(api.adminAnalytics.global).toHaveBeenCalledTimes(2);
    await screen.findByText('38 requests');
  });

  it('keeps presets, cards and dimension requests aligned across UTC midnight', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-15T23:59:59Z'));
    render(<Dashboard />);
    await act(async () => vi.advanceTimersByTimeAsync(0));
    expect(api.adminAnalytics.global).toHaveBeenLastCalledWith(expect.objectContaining({
      from: '2026-12-08', to: '2026-12-14',
    }));
    await act(async () => vi.advanceTimersByTimeAsync(1001));
    const next = { mode: 'history', range: '7d', from: '2026-12-09', to: '2026-12-15' };
    expect(api.adminAnalytics.global).toHaveBeenLastCalledWith(next);
    expect(api.adminAnalytics.trend).toHaveBeenLastCalledWith(next);
    fireEvent.click(button('Agent'));
    await act(async () => vi.advanceTimersByTimeAsync(0));
    expect(api.adminAnalytics.byAgent).toHaveBeenLastCalledWith(expect.objectContaining(next));
    fireEvent.click(button('Custom'));
    expect((screen.getByLabelText('Start date') as HTMLInputElement).value).toBe(next.from);
    expect((screen.getByLabelText('End date') as HTMLInputElement).value).toBe(next.to);
  });

  it('lets users retry a failed period without displaying the previous totals', async () => {
    vi.mocked(api.adminAnalytics.global).mockResolvedValueOnce(summary(22)).mockRejectedValueOnce(new Error('Timeout'));
    render(<Dashboard />);
    await screen.findByText('22 requests');
    fireEvent.click(button('Yesterday'));
    expect((await screen.findByRole('alert')).textContent).toContain('Timeout');
    expect(screen.queryByText('22 requests')).toBeNull();
    fireEvent.click(button('Retry'));
    await screen.findByText('38 requests');
    expect(api.adminAnalytics.global).toHaveBeenLastCalledWith(expect.objectContaining({ mode: 'history', range: '1d' }));
  });
});

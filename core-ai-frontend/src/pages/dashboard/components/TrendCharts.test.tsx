import { fireEvent, render, screen, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { TrendPoint } from '../../../api/client';
import DimensionTrendChart from './DimensionTrendChart';
import GlobalTrendChart from './GlobalTrendChart';

function point(timestamp: string, inputTokens = 1000): TrendPoint {
  return { timestamp, inputTokens, outputTokens: 7, cachedTokens: 1, costUsd: 0.00123456, callCount: 2 };
}

function localTime(timestamp: string) {
  return new Date(timestamp).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

function localDateTime(timestamp: string) {
  return new Date(timestamp).toLocaleString([], {
    year: 'numeric', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', timeZoneName: 'short',
  });
}

describe('Analytics trends', () => {
  beforeEach(() => {
    vi.stubGlobal('ResizeObserver', class {
      observe() {}
      disconnect() {}
    });
    vi.spyOn(HTMLDivElement.prototype, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 960, 240));
  });

  it.each([7, 30])('shows UTC days for a %i-day history and local hours after switching to real-time', days => {
    const data = Array.from({ length: days }, (_, i) => point(new Date(Date.UTC(2026, 10, days - i)).toISOString()));
    const { rerender } = render(<GlobalTrendChart mode="history" data={data} loading={false} />);

    expect(screen.getByText('11/1')).toBeTruthy();
    expect(screen.getByText(`11/${days}`)).toBeTruthy();
    fireEvent.focus(screen.getByRole('application'));
    expect(screen.getByText('2026-11-01 UTC')).toBeTruthy();
    expect(screen.getByText('$0.0012')).toBeTruthy();
    expect(screen.getByText((1000).toLocaleString())).toBeTruthy();
    expect(data[0].timestamp).toBe(new Date(Date.UTC(2026, 10, days)).toISOString());

    const hours = [point('2026-12-15T04:00:00Z'), point('2026-12-15T05:00:00Z')];
    rerender(<GlobalTrendChart mode="realtime" data={hours} loading={false} />);
    expect(screen.getByText(localTime(hours[0].timestamp))).toBeTruthy();
    expect(screen.getByText(localTime(hours[1].timestamp))).toBeTruthy();
    expect(screen.getByText(localDateTime(hours[0].timestamp))).toBeTruthy();
  });

  it('orders sparse series by timestamp and keeps each hour in both top and detail views', async () => {
    const early = point('2026-12-15T02:00:00Z', 12);
    const middle = point('2026-12-15T03:00:00Z', 23);
    const late = point('2026-12-15T04:00:00Z', 34);
    const trends = new Map([
      ['a', [late, middle]],
      ['b', [point(middle.timestamp, 26), early]],
    ]);
    const { rerender } = render(<DimensionTrendChart mode="realtime" dimension="model" trends={trends} loading={false} />);

    for (const p of [early, middle, late]) expect(screen.getByText(localTime(p.timestamp))).toBeTruthy();
    const chart = screen.getByRole('application');
    fireEvent.focus(chart);
    expect(screen.getByText(localDateTime(early.timestamp))).toBeTruthy();
    expect(screen.getByText('19')).toBeTruthy();
    fireEvent.keyDown(chart, { key: 'ArrowRight' });
    expect(await screen.findByText(localDateTime(middle.timestamp))).toBeTruthy();
    const tooltip = within(screen.getByRole('list'));
    expect(tooltip.getByText('30')).toBeTruthy();
    expect(tooltip.getByText('33')).toBeTruthy();
    fireEvent.keyDown(chart, { key: 'ArrowRight' });
    expect(await screen.findByText('41')).toBeTruthy();

    rerender(<DimensionTrendChart mode="realtime" dimension="model" trends={new Map([['a', [late, middle]]])} loading={false} />);
    expect(screen.queryByText(localTime(early.timestamp))).toBeNull();
    expect(screen.getByText(localTime(middle.timestamp))).toBeTruthy();
    expect(screen.getByText(localTime(late.timestamp))).toBeTruthy();
  });

  it('keeps both ends of long custom history ranges', () => {
    const days = Array.from({ length: 365 }, (_, i) => point(new Date(Date.UTC(2025, 0, i + 1)).toISOString()));
    const trends = new Map([['a', days]]);
    render(<DimensionTrendChart mode="history" dimension="model" trends={trends} loading={false} />);

    expect(screen.getByText('1/1')).toBeTruthy();
    expect(screen.getByText('12/31')).toBeTruthy();
  });

  it('keeps dates from different years distinct when their month and day match', async () => {
    const trends = new Map([['a', [point('2026-01-01T00:00:00Z'), point('2025-01-01T00:00:00Z')]]]);
    render(<DimensionTrendChart mode="history" dimension="model" trends={trends} loading={false} />);

    const chart = screen.getByRole('application');
    fireEvent.focus(chart);
    expect(screen.getByText('2025-01-01 UTC')).toBeTruthy();
    fireEvent.keyDown(chart, { key: 'ArrowRight' });
    expect(await screen.findByText('2026-01-01 UTC')).toBeTruthy();
  });
});

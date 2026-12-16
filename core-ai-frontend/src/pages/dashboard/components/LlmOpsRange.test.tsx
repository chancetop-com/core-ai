import { useState } from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { api, type LlmMetrics } from '../../../api/client';
import LlmOps from './LlmOps';

vi.mock('recharts', async importOriginal => ({
  ...await importOriginal<typeof import('recharts')>(),
  ResponsiveContainer: () => null,
}));

function Monitor() {
  const [hours, setHours] = useState(6);
  return <LlmOps hours={hours} onHoursChange={setHours} />;
}

function spyOnLlmMetrics() {
  return vi.spyOn(api.adminAnalytics, 'llmMetrics');
}

function metrics(windowMinutes: number, bucketMinutes: number): LlmMetrics {
  return { windowMinutes, bucketMinutes, models: [], points: [] };
}

function localIso(year: number, month: number, day: number, hour = 0, minute = 0) {
  return new Date(year, month - 1, day, hour, minute).toISOString();
}

function button(name: string) {
  return screen.getByRole('button', { name });
}

describe('LlmOps custom time range', () => {
  let load: ReturnType<typeof spyOnLlmMetrics>;

  beforeEach(() => {
    vi.restoreAllMocks();
    load = spyOnLlmMetrics().mockImplementation(async params => {
      const bucket = params.bucketMinutes ?? 1;
      if (params.from && params.to) {
        const minutes = Math.round((new Date(params.to).getTime() - new Date(params.from).getTime()) / 60_000);
        return metrics(minutes, bucket);
      }
      return metrics(params.minutes ?? 60, bucket);
    });
  });

  it('offers a day-level draft and queries the chosen window with its own bucket', async () => {
    render(<Monitor />);
    await screen.findByText('Requests');
    expect(load).toHaveBeenCalledWith({ minutes: 360, bucketMinutes: 5 });

    fireEvent.click(button('Custom'));
    expect(screen.getByRole('dialog', { name: 'Custom time range' })).toBeTruthy();
    const start = screen.getByLabelText('Start') as HTMLInputElement;
    const end = screen.getByLabelText('End') as HTMLInputElement;
    const now = new Date();
    const today = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`;
    expect(start.value).toBe(`${today}T00:00`);
    expect(end.value.startsWith(`${today}T`)).toBe(true);

    fireEvent.change(start, { target: { value: '2026-12-14T00:00' } });
    fireEvent.change(end, { target: { value: '2026-12-15T00:00' } });
    fireEvent.click(button('Apply'));

    await waitFor(() => expect(load).toHaveBeenLastCalledWith({
      from: localIso(2026, 12, 14),
      to: localIso(2026, 12, 15),
      bucketMinutes: 15,
    }));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByRole('group', { name: 'Time range' }).contains(button('Custom'))).toBe(true);
    expect(button('Custom').getAttribute('aria-pressed')).toBe('true');
    expect(button('6h').getAttribute('aria-pressed')).toBe('false');
    const info = await screen.findByText(/bucket 15m/);
    expect(info.textContent).toContain('12-14 00:00 – 12-15 00:00');
    expect(info.textContent).not.toContain('auto refresh');
  });

  it('accepts ranges finer than a day down to the minute', async () => {
    render(<Monitor />);
    await screen.findByText('Requests');

    fireEvent.click(button('Custom'));
    fireEvent.change(screen.getByLabelText('Start'), { target: { value: '2026-12-15T09:30' } });
    fireEvent.change(screen.getByLabelText('End'), { target: { value: '2026-12-15T10:40' } });
    fireEvent.click(button('Apply'));

    await waitFor(() => expect(load).toHaveBeenLastCalledWith({
      from: localIso(2026, 12, 15, 9, 30),
      to: localIso(2026, 12, 15, 10, 40),
      bucketMinutes: 5,
    }));
  });

  it('keeps the picker open and rejects inverted, oversized or incomplete ranges', async () => {
    render(<Monitor />);
    await screen.findByText('Requests');

    fireEvent.click(button('Custom'));
    const start = screen.getByLabelText('Start');
    const end = screen.getByLabelText('End');

    fireEvent.change(start, { target: { value: '2026-12-15T00:00' } });
    fireEvent.change(end, { target: { value: '2026-12-14T00:00' } });
    expect(screen.getByRole('alert').textContent).toBe('End must be after start.');
    expect(button('Apply').hasAttribute('disabled')).toBe(true);

    fireEvent.change(end, { target: { value: '2026-12-23T00:00' } });
    expect(screen.getByRole('alert').textContent).toBe('Range cannot exceed 7 days.');
    expect(button('Apply').hasAttribute('disabled')).toBe(true);

    fireEvent.change(start, { target: { value: '' } });
    expect(screen.getByRole('alert').textContent).toBe('Select both a start and an end.');
    expect(button('Apply').hasAttribute('disabled')).toBe(true);
    expect(load).toHaveBeenCalledTimes(1);

    fireEvent.click(button('Cancel'));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(button('Custom').getAttribute('aria-pressed')).toBe('false');
  });

  it('stops polling a custom range and resumes polling after returning to a rolling window', async () => {
    vi.useFakeTimers();
    try {
      render(<Monitor />);
      await act(async () => { await vi.advanceTimersByTimeAsync(0); });
      expect(load).toHaveBeenCalledTimes(1);

      fireEvent.click(button('Custom'));
      fireEvent.change(screen.getByLabelText('Start'), { target: { value: '2026-12-14T00:00' } });
      fireEvent.change(screen.getByLabelText('End'), { target: { value: '2026-12-15T00:00' } });
      fireEvent.click(button('Apply'));
      await act(async () => { await vi.advanceTimersByTimeAsync(0); });
      expect(load).toHaveBeenCalledTimes(2);

      await act(async () => { await vi.advanceTimersByTimeAsync(180_000); });
      expect(load).toHaveBeenCalledTimes(2);

      fireEvent.click(button('1h'));
      await act(async () => { await vi.advanceTimersByTimeAsync(0); });
      expect(load).toHaveBeenLastCalledWith({ minutes: 60, bucketMinutes: 1 });
      expect(load).toHaveBeenCalledTimes(3);

      await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
      expect(load).toHaveBeenCalledTimes(4);
    } finally {
      vi.useRealTimers();
    }
  });
});

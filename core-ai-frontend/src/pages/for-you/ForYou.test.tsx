import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, type ForYouDashboard, type ForYouTokenUsage } from '../../api/client';
import ForYou from './ForYou';

vi.mock('../../api/auth', () => ({
  useAuth: () => ({ user: { userId: 'u1', name: 'Xander' } }),
}));

vi.mock('../../api/capabilities', () => ({
  useCapabilities: () => ({ datasetReports: false }),
}));

vi.mock('../../hooks/useChristmasTheme', () => ({
  useChristmasTheme: () => ({ enabled: false, setEnabled: vi.fn() }),
  triggerChristmasBurst: vi.fn(),
}));

const EMPTY_DASHBOARD: ForYouDashboard = {
  report_count: 0,
  todo_count: 0,
  active_todo_count: 0,
  file_count: 0,
  recent_sessions: [],
  recent_reports: [],
  active_todos: [],
  recent_files: [],
};

function makeDay(date: string, input = 0, output = 0, cost = 0) {
  return {
    date,
    input_tokens: input,
    output_tokens: output,
    total_tokens: input + output,
    cached_tokens: 0,
    cost_usd: cost,
  };
}

function makeUsage(daily: ReturnType<typeof makeDay>[]): ForYouTokenUsage {
  const input = daily.reduce((sum, d) => sum + d.input_tokens, 0);
  const output = daily.reduce((sum, d) => sum + d.output_tokens, 0);
  const cost = Math.round(daily.reduce((sum, d) => sum + d.cost_usd, 0) * 10000) / 10000;
  return {
    total_input_tokens: input,
    total_output_tokens: output,
    total_tokens: input + output,
    total_cached_tokens: 0,
    total_cost_usd: cost,
    daily,
  };
}

function renderForYou() {
  return render(
    <MemoryRouter>
      <ForYou />
    </MemoryRouter>,
  );
}

function xAxisTicks(container: HTMLElement): string[] {
  return Array.from(container.querySelectorAll('.recharts-xAxis-tick-labels .recharts-cartesian-axis-tick-value'))
    .map(el => el.textContent ?? '');
}

describe('ForYou Token & Cost', () => {
  beforeEach(() => {
    vi.stubGlobal('ResizeObserver', class {
      observe() {}
      disconnect() {}
    });
    vi.spyOn(HTMLDivElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLDivElement) {
      if (this.classList.contains('recharts-legend-wrapper')) {
        return new DOMRect(0, 0, 960, 24);
      }
      return new DOMRect(0, 0, 960, 220);
    });
    vi.spyOn(api.forYou, 'dashboard').mockResolvedValue(EMPTY_DASHBOARD);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('displays 0 totals, $0.00 cost, and the zero-filled chart when there is no usage in the period', async () => {
    const emptyWeek = makeUsage([
      makeDay('2026-12-19'),
      makeDay('2026-12-20'),
      makeDay('2026-12-21'),
      makeDay('2026-12-22'),
      makeDay('2026-12-23'),
      makeDay('2026-12-24'),
      makeDay('2026-12-25'),
    ]);
    vi.spyOn(api.forYou, 'tokenUsage').mockResolvedValue(emptyWeek);

    const { container } = renderForYou();

    expect(await screen.findByText('$0.00')).toBeTruthy();
    expect(screen.queryByText('< $0.01')).toBeNull();
    expect(screen.queryByText('No token usage data for this period.')).toBeNull();
    expect(screen.getAllByText('0').length).toBeGreaterThanOrEqual(3);
    await waitFor(() => {
      expect(xAxisTicks(container)).toEqual(['12-19', '12-20', '12-21', '12-22', '12-23', '12-24', '12-25']);
    });
  });

  it('renders all 7 days including unused days and formats single-day yesterday range with full date and dots', async () => {
    const sevenDays = makeUsage([
      makeDay('2026-12-19'),
      makeDay('2026-12-20'),
      makeDay('2026-12-21'),
      makeDay('2026-12-22'),
      makeDay('2026-12-23'),
      makeDay('2026-12-24', 250_000, 1000, 0.30),
      makeDay('2026-12-25', 336_900, 700, 0.11),
    ]);
    const yesterdayOnly = makeUsage([
      makeDay('2026-12-24', 250_000, 1000, 0.30),
    ]);
    const tokenUsageSpy = vi.spyOn(api.forYou, 'tokenUsage').mockImplementation(async (range) => (
      range === 'yesterday' ? yesterdayOnly : sevenDays
    ));

    const { container } = renderForYou();

    expect(await screen.findByText('$0.41')).toBeTruthy();
    await waitFor(() => {
      expect(xAxisTicks(container)).toEqual(['12-19', '12-20', '12-21', '12-22', '12-23', '12-24', '12-25']);
    });

    fireEvent.click(screen.getByRole('button', { name: 'Yest' }));

    expect(await screen.findByText('$0.30')).toBeTruthy();
    expect(tokenUsageSpy).toHaveBeenLastCalledWith('yesterday');
    await waitFor(() => {
      expect(xAxisTicks(container)).toEqual(['2026-12-24']);
      expect(container.querySelectorAll('.recharts-line-dots circle').length).toBe(2);
    });

    fireEvent.focus(screen.getByRole('application'));
    const tooltip = within(screen.getByRole('status'));
    expect(await tooltip.findByText('2026-12-24')).toBeTruthy();
    expect(tooltip.getByText('251.0K')).toBeTruthy();
    expect(tooltip.getByText('$0.3000')).toBeTruthy();
  });

  it('pre-fills Custom date inputs with the same 7-day UTC window as 7d', async () => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-12-25T10:07:00Z'));

    const emptyWeek = makeUsage([
      makeDay('2026-12-19'),
      makeDay('2026-12-20'),
      makeDay('2026-12-21'),
      makeDay('2026-12-22'),
      makeDay('2026-12-23'),
      makeDay('2026-12-24'),
      makeDay('2026-12-25'),
    ]);
    const tokenUsageSpy = vi.spyOn(api.forYou, 'tokenUsage').mockResolvedValue(emptyWeek);

    const { container } = renderForYou();
    expect(await screen.findByText('$0.00')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Custom' }));

    const dateInputs = Array.from(container.querySelectorAll('input[type="date"]')) as HTMLInputElement[];
    expect(dateInputs.map(input => input.value)).toEqual(['2026-12-19', '2026-12-25']);
    expect(tokenUsageSpy).toHaveBeenLastCalledWith(undefined, '2026-12-19', '2026-12-25');
  });
});

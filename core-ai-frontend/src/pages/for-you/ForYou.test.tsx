import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, type ForYouDashboard, type ForYouMediaUsage, type ForYouTokenUsage, type HourlyTokenUsage } from '../../api/client';
import ForYou from './ForYou';

vi.mock('../../api/auth', () => ({
  useAuth: () => ({ user: { userId: 'u1', name: 'Xander' } }),
}));

vi.mock('../../api/capabilities', () => ({
  useCapabilities: () => ({ datasetReports: false }),
}));

const newYear = vi.hoisted(() => ({ on: false, offered: false }));
vi.mock('../../components/new-year/useNewYearTheme', () => ({ useNewYearTheme: () => newYear }));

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

function makeHours(date: string, active: Record<number, { input: number; output: number; cost: number }> = {}): HourlyTokenUsage[] {
  return Array.from({ length: 24 }, (_, hour) => {
    const entry = active[hour];
    const input = entry?.input ?? 0;
    const output = entry?.output ?? 0;
    return {
      hour: `${date}T${String(hour).padStart(2, '0')}:00:00Z`,
      input_tokens: input,
      output_tokens: output,
      total_tokens: input + output,
      cached_tokens: 0,
      cost_usd: entry?.cost ?? 0,
    };
  });
}

function makeUsage(
  daily: ReturnType<typeof makeDay>[],
  hourly: HourlyTokenUsage[] = [],
  media?: ForYouMediaUsage,
): ForYouTokenUsage {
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
    hourly,
    media,
  };
}

function emptyMedia(): ForYouMediaUsage {
  return {
    available: true,
    image_jobs: 0,
    image_count: 0,
    image_cost_usd: 0,
    image_unpriced_jobs: 0,
    video_jobs: 0,
    video_seconds: 0,
    video_unknown_duration_jobs: 0,
    video_cost_usd: 0,
    video_unpriced_jobs: 0,
    total_cost_usd: 0,
    daily: [],
    hourly: [],
    models: [],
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
    vi.spyOn(HTMLDivElement.prototype, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 960, 200));
    vi.spyOn(api.forYou, 'dashboard').mockResolvedValue(EMPTY_DASHBOARD);
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('displays 0 totals, $0.00 cost, and the zero-filled daily chart when there is no usage in the period', async () => {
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
    expect(screen.queryByText('No usage data for this period.')).toBeNull();
    expect(screen.queryByText('Images & Videos')).toBeNull();
    expect(screen.getAllByText('0').length).toBeGreaterThanOrEqual(3);
    expect(screen.getByText('2026-12-19 – 2026-12-25 · UTC')).toBeTruthy();
    await waitFor(() => {
      expect(xAxisTicks(container)).toEqual(['12-19', '12-20', '12-21', '12-22', '12-23', '12-24', '12-25']);
    });
  });

  it('renders a 24-hour bar + line chart for Yest and omits empty single-point chart when hourly is absent', async () => {
    const sevenDays = makeUsage([
      makeDay('2026-12-19'),
      makeDay('2026-12-20'),
      makeDay('2026-12-21'),
      makeDay('2026-12-22'),
      makeDay('2026-12-23'),
      makeDay('2026-12-24', 250_000, 1000, 0.30),
      makeDay('2026-12-25', 336_900, 700, 0.11),
    ]);
    const yesterdayHourly = makeUsage(
      [makeDay('2026-12-24', 250_000, 1000, 0.30)],
      makeHours('2026-12-24', { 0: { input: 250_000, output: 1000, cost: 0.30 } }),
    );
    const tokenUsageSpy = vi.spyOn(api.forYou, 'tokenUsage').mockImplementation(async (range) => (
      range === 'yesterday' ? yesterdayHourly : sevenDays
    ));

    const { container } = renderForYou();

    expect(await screen.findByText('$0.41')).toBeTruthy();
    await waitFor(() => {
      expect(xAxisTicks(container)).toEqual(['12-19', '12-20', '12-21', '12-22', '12-23', '12-24', '12-25']);
    });

    fireEvent.click(screen.getByRole('button', { name: 'Yest' }));

    expect(await screen.findByText('$0.30')).toBeTruthy();
    expect(tokenUsageSpy).toHaveBeenLastCalledWith('yesterday');
    expect(screen.getByText('2026-12-24 · Hourly (UTC)')).toBeTruthy();
    await waitFor(() => {
      const ticks = xAxisTicks(container);
      expect(ticks[0]).toBe('00:00');
      expect(ticks[ticks.length - 1]).toBe('23:00');
    });

    fireEvent.focus(screen.getByRole('application'));
    const tooltip = within(screen.getByRole('status'));
    expect(await tooltip.findByText('2026-12-24 00:00 UTC')).toBeTruthy();
    expect(tooltip.getByText('251.0K')).toBeTruthy();
    expect(tooltip.getByText('$0.3000')).toBeTruthy();
  });

  it('omits the trend chart when a single archived day has no hourly data', async () => {
    const archivedSingleDay = makeUsage([makeDay('2026-10-01', 120_000, 500, 0.15)], []);
    vi.spyOn(api.forYou, 'tokenUsage').mockResolvedValue(archivedSingleDay);

    renderForYou();

    expect(await screen.findByText('$0.15')).toBeTruthy();
    expect(screen.queryByRole('application')).toBeNull();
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

  it('hides the media strip when a user has zero image and video jobs', async () => {
    const textOnly = makeUsage(
      [makeDay('2026-12-24', 100_000, 2_000, 0.12), makeDay('2026-12-25', 50_000, 1_000, 0.06)],
      [],
      emptyMedia(),
    );
    vi.spyOn(api.forYou, 'tokenUsage').mockResolvedValue(textOnly);

    renderForYou();

    expect(await screen.findByText('$0.18')).toBeTruthy();
    expect(screen.queryByText('Images & Videos')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Details' })).toBeNull();
  });

  it('renders progressive media summary, expandable model table, and media tooltip details', async () => {
    const media: ForYouMediaUsage = {
      available: true,
      image_jobs: 2,
      image_count: 3,
      image_cost_usd: 0.12,
      image_unpriced_jobs: 0,
      video_jobs: 2,
      video_seconds: 5,
      video_unknown_duration_jobs: 1,
      video_cost_usd: 0.16,
      video_unpriced_jobs: 1,
      total_cost_usd: 0.28,
      daily: [
        {
          bucket: '2026-12-24',
          image_jobs: 2,
          image_count: 3,
          image_cost_usd: 0.12,
          image_unpriced_jobs: 0,
          video_jobs: 1,
          video_seconds: 5,
          video_unknown_duration_jobs: 0,
          video_cost_usd: 0.16,
          video_unpriced_jobs: 0,
          total_cost_usd: 0.28,
        },
        {
          bucket: '2026-12-25',
          image_jobs: 0,
          image_count: 0,
          image_cost_usd: 0,
          image_unpriced_jobs: 0,
          video_jobs: 1,
          video_seconds: 0,
          video_unknown_duration_jobs: 1,
          video_cost_usd: 0,
          video_unpriced_jobs: 1,
          total_cost_usd: 0,
        },
      ],
      hourly: [],
      models: [
        {
          model: 'seedance-2',
          media_type: 'video',
          job_count: 2,
          image_count: 0,
          video_seconds: 5,
          unknown_duration_jobs: 1,
          cost_usd: 0.16,
          unpriced_jobs: 1,
        },
        {
          model: 'gpt-image-1',
          media_type: 'image',
          job_count: 2,
          image_count: 3,
          video_seconds: 0,
          unknown_duration_jobs: 0,
          cost_usd: 0.12,
          unpriced_jobs: 0,
        },
      ],
    };
    const mixed = makeUsage(
      [makeDay('2026-12-24', 250_000, 1_000, 0.30), makeDay('2026-12-25', 100_000, 500, 0.05)],
      [],
      media,
    );
    vi.spyOn(api.forYou, 'tokenUsage').mockResolvedValue(mixed);

    renderForYou();

    expect(await screen.findByText('Images & Videos')).toBeTruthy();
    expect(screen.getByText('3 images (2 jobs)')).toBeTruthy();
    expect(screen.getByText('2 videos · 5s+ est.')).toBeTruthy();
    expect(screen.getByText('· $0.16 · 1 unpriced job')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Details' }));
    expect(screen.getByText('seedance-2')).toBeTruthy();
    expect(screen.getByText('gpt-image-1')).toBeTruthy();

    fireEvent.focus(screen.getByRole('application'));
    const tooltip = within(screen.getByRole('status'));
    expect(await tooltip.findByText('2026-12-24 UTC')).toBeTruthy();
    expect(tooltip.getByText('3 images (2 jobs) · $0.12')).toBeTruthy();
    expect(tooltip.getByText('1 video · 5s est. · $0.16')).toBeTruthy();
  });

  it('shows Unpriced and renders media jobs chart for pure-media zero-token users', async () => {
    const pureMedia: ForYouMediaUsage = {
      available: true,
      image_jobs: 0,
      image_count: 0,
      image_cost_usd: 0,
      image_unpriced_jobs: 0,
      video_jobs: 1,
      video_seconds: 0,
      video_unknown_duration_jobs: 1,
      video_cost_usd: 0,
      video_unpriced_jobs: 1,
      total_cost_usd: 0,
      daily: [
        {
          bucket: '2026-12-24',
          image_jobs: 0,
          image_count: 0,
          image_cost_usd: 0,
          image_unpriced_jobs: 0,
          video_jobs: 1,
          video_seconds: 0,
          video_unknown_duration_jobs: 1,
          video_cost_usd: 0,
          video_unpriced_jobs: 1,
          total_cost_usd: 0,
        },
      ],
      hourly: Array.from({ length: 24 }, (_, hour) => ({
        bucket: `2026-12-24T${String(hour).padStart(2, '0')}:00:00Z`,
        image_jobs: 0,
        image_count: 0,
        image_cost_usd: 0,
        image_unpriced_jobs: 0,
        video_jobs: hour === 9 ? 1 : 0,
        video_seconds: 0,
        video_unknown_duration_jobs: hour === 9 ? 1 : 0,
        video_cost_usd: 0,
        video_unpriced_jobs: hour === 9 ? 1 : 0,
        total_cost_usd: 0,
      })),
      models: [
        {
          model: 'seedance-2',
          media_type: 'video',
          job_count: 1,
          image_count: 0,
          video_seconds: 0,
          unknown_duration_jobs: 1,
          cost_usd: 0,
          unpriced_jobs: 1,
        },
      ],
    };
    const usage = makeUsage([makeDay('2026-12-24', 0, 0, 0)], [], pureMedia);
    vi.spyOn(api.forYou, 'tokenUsage').mockResolvedValue(usage);

    renderForYou();

    expect(await screen.findByText('1 video')).toBeTruthy();
    expect(screen.getByText('· Unpriced')).toBeTruthy();
    expect(screen.getByText('Video jobs')).toBeTruthy();
    expect(screen.getByText('2026-12-24 · Images & Videos Hourly (UTC)')).toBeTruthy();
    expect(screen.queryByText('Image jobs')).toBeNull();
    expect(screen.queryByText('0s')).toBeNull();
  });

  it('shows unavailable notice when media query degrades while keeping token usage visible', async () => {
    const degraded = makeUsage(
      [makeDay('2026-12-24', 100_000, 1_000, 0.12), makeDay('2026-12-25', 0, 0, 0)],
      [],
      { ...emptyMedia(), available: false },
    );
    vi.spyOn(api.forYou, 'tokenUsage').mockResolvedValue(degraded);

    renderForYou();

    expect(await screen.findByText('$0.12')).toBeTruthy();
    expect(screen.getByText('Image & video generation usage is temporarily unavailable.')).toBeTruthy();
  });

  it('clears stale usage and shows retry alert when switching range fails', async () => {
    const sevenDays = makeUsage([makeDay('2026-12-24', 200_000, 1_000, 0.25), makeDay('2026-12-25', 0, 0, 0)]);
    const spy = vi.spyOn(api.forYou, 'tokenUsage')
      .mockResolvedValueOnce(sevenDays)
      .mockRejectedValueOnce(new Error('network error'))
      .mockResolvedValueOnce(sevenDays);

    renderForYou();
    expect(await screen.findByText('$0.25')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: 'Yest' }));

    expect(await screen.findByText('network error')).toBeTruthy();
    expect(screen.queryByText('$0.25')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('$0.25')).toBeTruthy();
    expect(spy).toHaveBeenCalledTimes(3);
  });
});

describe('ForYou at the turn of the year', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date(2026, 11, 29));
    vi.spyOn(api.forYou, 'dashboard').mockResolvedValue(EMPTY_DASHBOARD);
    vi.spyOn(api.forYou, 'tokenUsage').mockResolvedValue(makeUsage([]));
  });

  afterEach(() => {
    Object.assign(newYear, { on: false, offered: false });
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('greets with the wall and leads to the review of the year', async () => {
    Object.assign(newYear, { on: true, offered: true });
    renderForYou();

    expect((await screen.findByRole('heading', { level: 1 })).textContent).toBe('辞旧迎新Almost 2027, Xander');
    expect(screen.getByRole('link', { name: 'Open my 2026' }).getAttribute('href')).toBe('/year-in-review/2026');
  });

  it('still leads to the review when the theme is off, and no longer when the season is over', async () => {
    newYear.offered = true;
    const { unmount } = renderForYou();
    expect((await screen.findByRole('link', { name: /Your 2026 in review/ })).getAttribute('href')).toBe('/year-in-review/2026');
    unmount();

    newYear.offered = false;
    renderForYou();
    expect((await screen.findByRole('heading', { level: 1 })).textContent).toBe('For You, Xander');
    expect(screen.queryByRole('link', { name: /in review/ })).toBeNull();
  });
});

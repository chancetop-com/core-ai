// The Usage page: how many tokens and requests this computer (Local) or the signed-in account
// (Cloud) used. The two are separate ledgers — a local chat on a server model is in both — so the
// page shows one at a time and never adds them up.
import {
  formatCount,
  formatDuration,
  formatPercent,
  formatUsd,
  successRate,
  totalTokens,
  type CloudModelUsage,
  type CloudUsage,
  type CloudUsageDay,
  type UsageBreakdownRow,
  type UsageBucketUnit,
  type UsageEnvelope,
  type UsageProject,
  type UsageQuery,
  type UsageRange,
  type UsageReport,
  type UsageRequest,
  type UsageStatus,
  type UsageTotals,
} from '../../shared/usage';
import type { ToolUsageReport } from '../../shared/toolUsage';
import { chartLegend, columnChart, type ChartSeries } from './columnChart';
import { cachedShare, cardHead, costText, dataTable, el, keepFocus, moreButton, segmented, shareCell, stacked } from './parts';
import { planSection, type PlanBridge } from './planSection';
import { refreshSourcesCard, sourcesCard } from './sourcesCard';

export interface UsageBridge extends PlanBridge {
  usageTools(range: UsageRange): Promise<UsageEnvelope<ToolUsageReport>>;
  usageReport(query: UsageQuery): Promise<UsageEnvelope<UsageReport>>;
  usageCloud(range: UsageRange): Promise<UsageEnvelope<CloudUsage>>;
}

export interface UsageHost extends UsageBridge {
  projectName(workspace: string): string;
  openSession(workspace: string, sessionId: string): void;
  signIn(onSuccess: () => void): void;
}

type Source = 'local' | 'cloud';
type Metric = 'tokens' | 'requests' | 'cost';

const REQUEST_PAGE = 20;
const COLLAPSED_ROWS = 6;

const LOCAL_RANGES: Array<[UsageRange, string]> = [['today', 'Today'], ['7d', '7 days'], ['30d', '30 days'], ['all', 'All time']];
const CLOUD_RANGES: Array<[UsageRange, string]> = [['today', 'Today'], ['7d', '7 days'], ['30d', '30 days'], ['90d', '90 days']];
const METRICS: Array<[Metric, string]> = [['tokens', 'Tokens'], ['requests', 'Requests'], ['cost', 'Cost']];
const STATUS_LABELS: Record<UsageStatus, string> = {
  completed: 'Completed',
  failed: 'Failed',
  cancelled: 'Cancelled',
  running: 'Running',
  unfinished: 'Unfinished',
};

const COLOR = {
  cached: 'var(--usage-cached)',
  input: 'var(--usage-input)',
  output: 'var(--usage-output)',
  single: 'var(--accent)',
  failed: 'var(--red)',
  other: 'var(--faint)',
};

/** Choices survive leaving the page; they reset with the window, like the other panels' filters. */
const choice = {
  source: 'local' as Source,
  localRange: '7d' as UsageRange,
  cloudRange: '7d' as UsageRange,
  project: null as string | null,
  metric: 'tokens' as Metric,
  asTable: false,
  allProjects: false,
  requestLimit: REQUEST_PAGE,
};

let mounted: { root: HTMLElement; reload: () => Promise<void> } | null = null;

export async function renderUsagePanel(host: UsageHost): Promise<HTMLElement> {
  const root = el('div', 'panel usage-panel');
  const hint = el('div', 'hint');
  const filters = el('div', 'usage-filters');
  const body = el('div', 'usage-body');
  root.append(el('h2', undefined, 'Usage'), planSection(host), filters, hint, body);

  let latest = 0;
  const reload = async (): Promise<void> => {
    const token = ++latest;
    body.classList.add('loading');
    const cloud = choice.source === 'cloud';
    hint.textContent = cloud
      ? 'What the core-ai server recorded for your account.'
      : 'Chats in this app and the core-ai terminal. Other tools appear under Models by source.';
    let content: HTMLElement[];
    let projects: UsageProject[] = [];
    if (cloud) {
      const response = await host.usageCloud(choice.cloudRange);
      if (token !== latest) return;
      content = response.ok ? cloudContent(response.result) : [failure(response, host, reload)];
    } else {
      const response = await host.usageReport({ range: choice.localRange, project: choice.project, requestLimit: choice.requestLimit });
      if (token !== latest) return;
      if (response.ok) projects = response.result.allProjects;
      content = response.ok ? localContent(response.result, host, reload) : [failure(response, host, reload)];
    }
    keepFocus(filters, () => filters.replaceChildren(...filterControls(projects, host, reload)));
    keepFocus(body, () => body.replaceChildren(...content));
    body.classList.remove('loading');
  };
  mounted = { root, reload };
  await reload();
  return root;
}

/** A finished turn changes the ledger; repaint only while the page is on screen. */
export function refreshUsagePanel(): void {
  if (mounted?.root.isConnected && choice.source === 'local') void mounted.reload();
}

/** New records from the other tools only concern their own card. */
export function refreshToolUsage(): void {
  refreshSourcesCard();
}

function filterControls(projects: UsageProject[], host: UsageHost, reload: () => Promise<void>): HTMLElement[] {
  const controls = [
    segmented('Source', [['local', 'This computer'], ['cloud', 'Cloud account']], choice.source, (source) => {
      choice.source = source;
      void reload();
    }),
    choice.source === 'local'
      ? segmented('Period', LOCAL_RANGES, choice.localRange, (range) => {
        choice.localRange = range;
        choice.requestLimit = REQUEST_PAGE;
        void reload();
      })
      : segmented('Period', CLOUD_RANGES, choice.cloudRange, (range) => {
        choice.cloudRange = range;
        void reload();
      }),
  ];
  if (choice.source === 'local' && (projects.length > 1 || choice.project)) {
    const select = el('select', 'input usage-project-filter');
    select.setAttribute('aria-label', 'Project');
    select.append(new Option('All projects', ''));
    const named = projects.map((project) => ({ project, name: projectName(project, host) }))
      .sort((a, b) => a.name.localeCompare(b.name));
    for (const { project, name } of named) {
      const option = new Option(name, project.key);
      option.title = project.workspace ?? project.key;
      select.append(option);
    }
    select.value = choice.project ?? '';
    select.onchange = () => {
      choice.project = select.value || null;
      choice.requestLimit = REQUEST_PAGE;
      void reload();
    };
    controls.push(select);
  }
  return controls;
}

// ---------- local ----------

function localContent(report: UsageReport, host: UsageHost, reload: () => Promise<void>): HTMLElement[] {
  const { totals } = report;
  const sources = sourcesCard(report.sources, choice.project ? null : (range) => host.usageTools(range), report.range);
  if (totals.requests === 0) {
    const empty = el('div', 'usage-card usage-empty');
    empty.append(
      el('div', 'usage-empty-title', 'No core-ai requests in this period'),
      el('div', undefined, report.allProjects.length > 0
        ? 'Pick a longer period or another project.'
        : 'Send a message in a local chat and its usage shows up here.'),
    );
    return [empty, sources, footnote()];
  }
  const rate = successRate(totals);
  const outcomes = [
    totals.failed ? `${formatCount(totals.failed)} failed` : null,
    totals.cancelled ? `${formatCount(totals.cancelled)} cancelled` : null,
    totals.open ? `${formatCount(totals.open)} open` : null,
  ].filter((part) => part !== null);
  const tiles = el('div', 'usage-tiles');
  tiles.append(
    tile('Tokens', formatCount(totalTokens(totals)), cacheNote(totals)),
    tile('Requests', formatCount(totals.requests), totals.automatic
      ? `${formatCount(totals.requests - totals.automatic)} from you · ${formatCount(totals.automatic)} automatic`
      : 'All from your messages'),
    tile('Success rate', rate === null ? '—' : formatPercent(rate), outcomes.join(' · ') || 'No failures'),
    costTile(totals),
  );
  const cards = [tiles, localChart(report), sources];
  if (!choice.project && report.projects.length > 1) cards.push(projectsCard(report, host));
  return [...cards, requestsCard(report, host, reload), footnote()];
}

function costTile(totals: UsageTotals): HTMLElement {
  if (totals.unpriced === totals.requests - totals.open) return tile('Estimated cost', '—', 'No price for these models');
  return tile('Estimated cost', formatUsd(totals.costUsd), totals.unpriced
    ? `${formatCount(totals.unpriced)} requests have no price`
    : 'Not a bill');
}

function localChart(report: UsageReport): HTMLElement {
  const { buckets, unit } = report;
  const starts = buckets.map((bucket) => bucket.start);
  return chartCard(
    choice.metric,
    METRICS,
    unit,
    starts.map((start) => bucketName(start, unit)),
    starts.map((start) => bucketLabel(start, unit)),
    (metric) => metricSeries(metric, buckets),
  );
}

function metricSeries(metric: Metric, rows: UsageTotals[]): ChartSeries[] {
  if (metric === 'cost') return [{ name: 'Estimated cost', color: COLOR.single, values: rows.map((row) => row.costUsd) }];
  if (metric === 'requests') {
    return [
      { name: 'Completed', color: COLOR.single, values: rows.map((row) => row.completed) },
      { name: 'Failed', color: COLOR.failed, values: rows.map((row) => row.failed) },
      { name: 'Cancelled or open', color: COLOR.other, values: rows.map((row) => row.cancelled + row.open) },
    ];
  }
  return tokenSeries(rows);
}

function tokenSeries(rows: Array<Pick<UsageTotals, 'inputTokens' | 'outputTokens' | 'cachedTokens'>>): ChartSeries[] {
  return [
    { name: 'Cached input', color: COLOR.cached, values: rows.map((row) => Math.min(row.cachedTokens, row.inputTokens)) },
    { name: 'New input', color: COLOR.input, values: rows.map((row) => Math.max(0, row.inputTokens - row.cachedTokens)) },
    { name: 'Output', color: COLOR.output, values: rows.map((row) => row.outputTokens) },
  ];
}

function projectsCard(report: UsageReport, host: UsageHost): HTMLElement {
  const card = el('section', 'usage-card');
  const draw = (): void => {
    const rows = report.projects;
    const shown = choice.allProjects ? rows : rows.slice(0, COLLAPSED_ROWS);
    const total = totalTokens(report.totals);
    const content = [
      el('div', 'usage-card-head'),
      dataTable(
        ['Project', 'Requests', 'Input', 'Cached', 'Output', 'Cost'],
        shown.map((row) => [
          shareCell(projectName({ key: row.key ?? '', workspace: row.label }, host), totalTokens(row), total, row.label ?? undefined),
          formatCount(row.requests), formatCount(row.inputTokens), cachedShare(row), formatCount(row.outputTokens), costText(row),
        ]),
      ),
    ];
    content[0].append(el('h3', undefined, 'Projects'));
    if (rows.length > COLLAPSED_ROWS) {
      content.push(moreButton(choice.allProjects ? 'Show fewer' : `Show all ${rows.length}`, () => {
        choice.allProjects = !choice.allProjects;
        draw();
      }));
    }
    keepFocus(card, () => card.replaceChildren(...content));
  };
  draw();
  return card;
}

function requestsCard(report: UsageReport, host: UsageHost, reload: () => Promise<void>): HTMLElement {
  const card = el('section', 'usage-card');
  const { requests, totals } = report;
  card.append(
    cardHead('Requests', el('span', 'usage-card-note', `Latest ${formatCount(requests.length)} of ${formatCount(totals.requests)}`)),
    dataTable(
      ['Started', 'Session', 'Model', 'Status', 'Tokens', 'Cost', 'Duration'],
      requests.map((request) => [
        timeCell(request.startedAt, report.range),
        sessionCell(request, host),
        stacked(request.model ?? 'Not recorded', request.connection),
        statusCell(request.status),
        hasResult(request) ? tokenCell(request) : '—',
        hasResult(request) ? costText(request) : '—',
        request.durationMs === null ? '—' : formatDuration(request.durationMs),
      ]),
      ['usage-requests'],
    ),
  );
  if (requests.length < totals.requests) {
    card.append(moreButton('Show more', () => {
      choice.requestLimit += REQUEST_PAGE;
      void reload();
    }));
  }
  return card;
}

function sessionCell(request: UsageRequest, host: UsageHost): HTMLElement {
  const project = projectName(request.project, host);
  const cell = stacked(request.title ?? request.sessionId, request.automatic ? `${project} · automatic` : project);
  const { workspace } = request.project;
  if (!request.openable || !workspace) {
    cell.title = 'This session was deleted or its workspace is not open here';
    return cell;
  }
  const button = el('button', 'usage-session-link');
  button.type = 'button';
  button.title = 'Open session';
  button.append(...cell.childNodes);
  button.onclick = () => host.openSession(workspace, request.sessionId);
  return button;
}

function tokenCell(request: UsageRequest): HTMLElement {
  return stacked(formatCount(totalTokens(request)), `${formatCount(request.inputTokens)} in · ${formatCount(request.outputTokens)} out`);
}

function statusCell(status: UsageStatus): HTMLElement {
  const cell = el('span', `usage-status ${status}`, STATUS_LABELS[status]);
  if (status === 'unfinished') cell.title = 'The engine stopped before this request reported its usage';
  return cell;
}

function hasResult(request: UsageRequest): boolean {
  return request.status !== 'running' && request.status !== 'unfinished';
}

function footnote(): HTMLElement {
  return el('p', 'usage-footnote',
    'Read from the session records on this computer; sessions saved by older versions have none and are not counted. '
    + 'Undone and failed requests count, because their tokens were spent. Deleting a session keeps its counts, not its content. '
    + 'For Claude Code, Codex and Antigravity a request is one model response; for core-ai it is one turn.');
}

// ---------- cloud ----------

function cloudContent({ days, models }: CloudUsage): HTMLElement[] {
  const sum = (pick: (day: CloudUsageDay) => number): number => days.reduce((total, day) => total + pick(day), 0);
  const totals = {
    inputTokens: sum((day) => day.inputTokens),
    outputTokens: sum((day) => day.outputTokens),
    cachedTokens: sum((day) => day.cachedTokens),
  };
  const cost = sum((day) => day.costUsd);
  const tiles = el('div', 'usage-tiles');
  tiles.append(
    tile('Tokens', formatCount(totalTokens(totals)), cacheNote(totals)),
    tile('Input', formatCount(totals.inputTokens), `${formatCount(totals.cachedTokens)} from cache`),
    tile('Output', formatCount(totals.outputTokens), 'Written by the models'),
    tile('Estimated cost', formatUsd(cost), 'Not a bill'),
  );
  const content: HTMLElement[] = [tiles];
  if (days.length > 1) {
    const metrics = METRICS.filter(([key]) => key !== 'requests');
    const names = days.map((day) => dateText(utcDay(day.date), true));
    content.push(chartCard(
      choice.metric === 'cost' ? 'cost' : 'tokens',
      metrics,
      'day',
      names,
      days.map((day) => dateText(utcDay(day.date), false)),
      (metric) => metric === 'cost'
        ? [{ name: 'Estimated cost', color: COLOR.single, values: days.map((day) => day.costUsd) }]
        : tokenSeries(days),
    ));
  }
  if (models?.length) content.push(cloudModelsCard(models));
  content.push(el('p', 'usage-footnote',
    `Days are in UTC. ${models ? '' : 'This server does not report models yet; that needs a newer version. '}`
    + 'Local chats that run on this server\'s models are included here as well, so don\'t add the two views together.'));
  return content;
}

function cloudModelsCard(models: CloudModelUsage[]): HTMLElement {
  const total = models.reduce((sum, model) => sum + totalTokens(model), 0);
  const card = el('section', 'usage-card');
  const head = el('div', 'usage-card-head');
  head.append(el('h3', undefined, 'Models'));
  card.append(head, dataTable(
    ['Model', 'Requests', 'Input', 'Cached', 'Output', 'Cost'],
    models.map((model) => [
      shareCell(model.model ?? 'Model not recorded', totalTokens(model), total),
      formatCount(model.requests), formatCount(model.inputTokens), cachedShare(model), formatCount(model.outputTokens), costText(model),
    ]),
  ));
  return card;
}

function failure(error: { code: string; message: string }, host: UsageHost, reload: () => Promise<void>): HTMLElement {
  const card = el('div', 'usage-card usage-empty');
  const signedOut = error.code === 'not_signed_in';
  card.append(
    el('div', 'usage-empty-title', signedOut ? 'Sign in to see your cloud usage' : 'Could not load usage'),
    el('div', undefined, signedOut ? 'Cloud usage comes from your core-ai server account.' : error.message),
  );
  const button = el('button', 'btn small', signedOut ? 'Sign in' : 'Try again');
  button.type = 'button';
  button.onclick = () => signedOut ? host.signIn(() => void reload()) : void reload();
  card.append(button);
  return card;
}

// ---------- shared pieces ----------

function chartCard(initial: Metric, metrics: Array<[Metric, string]>, unit: UsageBucketUnit, names: string[], labels: string[],
  seriesOf: (metric: Metric) => ChartSeries[]): HTMLElement {
  const card = el('section', 'usage-card');
  const draw = (metric: Metric): void => {
    const series = seriesOf(metric);
    const format = metric === 'cost' ? formatUsd : formatCount;
    const title = `${metrics.find(([key]) => key === metric)?.[1]} per ${unit}`;
    const toggle = el('button', 'btn small', choice.asTable ? 'Chart' : 'Table');
    toggle.type = 'button';
    toggle.title = choice.asTable ? 'Show as chart' : 'Show as table';
    toggle.onclick = () => {
      choice.asTable = !choice.asTable;
      draw(metric);
    };
    const controls = el('div', 'usage-card-controls');
    controls.append(segmented('Measure', metrics, metric, (next) => {
      choice.metric = next;
      draw(next);
    }), toggle);
    const content = [cardHead(title, controls)];
    if (choice.asTable) {
      content.push(seriesTable(unit, names, series, format));
    } else {
      if (series.length > 1) {
        content.push(chartLegend(series.map((entry) => ({
          name: entry.name,
          color: entry.color,
          value: format(entry.values.reduce((sum, value) => sum + value, 0)),
        }))));
      }
      content.push(columnChart({
        names, labels, series, format, integer: metric !== 'cost',
        description: `${title}. Use the arrow keys to read each ${unit}.`,
      }));
    }
    keepFocus(card, () => card.replaceChildren(...content));
  };
  draw(initial);
  return card;
}

/** Newest first, and without the empty rows a chart needs but a table does not. */
function seriesTable(unit: UsageBucketUnit, names: string[], series: ChartSeries[], format: (value: number) => string): HTMLElement {
  const rows = names
    .map((name, index) => [name, ...series.map((entry) => entry.values[index])] as [string, ...number[]])
    .filter(([, ...values]) => values.some((value) => value > 0))
    .reverse()
    .map(([name, ...values]) => [name, ...values.map(format)]);
  return dataTable([unit.charAt(0).toUpperCase() + unit.slice(1), ...series.map((entry) => entry.name)], rows, ['usage-series']);
}

function tile(label: string, value: string, note: string): HTMLElement {
  const root = el('div', 'usage-tile');
  root.append(el('div', 'usage-tile-label', label), el('div', 'usage-tile-value', value), el('div', 'usage-tile-note', note));
  return root;
}

function cacheNote(totals: Pick<UsageTotals, 'inputTokens' | 'cachedTokens'>): string {
  return totals.inputTokens > 0 ? `${formatPercent(Math.min(1, totals.cachedTokens / totals.inputTokens))} of input cached` : 'No input';
}

function projectName(project: UsageProject, host: UsageHost): string {
  return project.workspace ? host.projectName(project.workspace) : project.key;
}

function bucketName(start: number, unit: UsageBucketUnit): string {
  const date = new Date(start);
  if (unit === 'hour') return date.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
  if (unit === 'month') return date.toLocaleDateString(undefined, { year: 'numeric', month: 'long' });
  return dateText(date, true);
}

function bucketLabel(start: number, unit: UsageBucketUnit): string {
  const date = new Date(start);
  if (unit === 'month') return date.toLocaleDateString(undefined, { year: '2-digit', month: 'short' });
  return unit === 'hour' ? bucketName(start, unit) : dateText(date, false);
}

function dateText(date: Date, weekday: boolean): string {
  return date.toLocaleDateString(undefined, { month: 'short', day: 'numeric', ...(weekday ? { weekday: 'short' } : {}) });
}

/** A UTC calendar date shown under its own name, whatever the local time zone. */
function utcDay(date: string): Date {
  const [year, month, day] = date.split('-').map(Number);
  return new Date(year, month - 1, day);
}

function timeCell(at: number, range: UsageRange): HTMLElement {
  const date = new Date(at);
  const time = date.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
  if (range === 'today') return stacked(time, null);
  const sameYear = date.getFullYear() === new Date().getFullYear();
  return stacked(date.toLocaleDateString(undefined, { month: 'short', day: 'numeric', ...(sameYear ? {} : { year: 'numeric' }) }), time);
}

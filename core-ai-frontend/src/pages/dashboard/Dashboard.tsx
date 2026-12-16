import { useEffect, useMemo, useState } from 'react';
import { Activity, ChartNoAxesCombined, Cpu } from 'lucide-react';
import ModeTimeSelector, { type AnalyticsFilter } from './components/ModeTimeSelector';
import RuntimeWatermarks from './components/RuntimeWatermarks';
import LlmOps from './components/LlmOps';
import GlobalSummaryCards from './components/GlobalSummaryCards';
import GlobalTrendChart from './components/GlobalTrendChart';
import DimensionTabs from './components/DimensionTabs';
import DimensionTable from './components/DimensionTable';
import DimensionTrendChart from './components/DimensionTrendChart';
import { api } from '../../api/client';
import type {
  AnalyticsGlobal,
  TrendPoint,
  DimensionAnalytics,
  AnalyticsDimension,
  AnalyticsParams,
} from '../../api/client';
import TabbedPage from '../../components/TabbedPage';
import './dashboard.css';

const VIEWS = [
  { key: 'analytics', label: 'Analytics', icon: ChartNoAxesCombined },
  { key: 'runtime', label: 'Runtime', icon: Activity },
  { key: 'llm', label: 'LLM Ops', icon: Cpu },
] as const;

type View = typeof VIEWS[number]['key'];

interface AnalyticsResult {
  params: AnalyticsParams;
  summary: AnalyticsGlobal;
  trend: TrendPoint[];
}

export default function Dashboard() {
  const [view, setView] = useState<View>('analytics');
  const [runtimeHours, setRuntimeHours] = useState(6);
  const [llmHours, setLlmHours] = useState(6);
  const [filter, setFilter] = useState<AnalyticsFilter>({ mode: 'history', period: { range: '7d' } });
  const [activeTab, setActiveTab] = useState<AnalyticsDimension>('source');
  const [sort, setSort] = useState('tokens');
  const [result, setResult] = useState<AnalyticsResult>();
  const [failure, setFailure] = useState<{ params: AnalyticsParams; message: string }>();

  const { period } = filter;
  const today = new Date().toISOString().slice(0, 10);
  const from = period.range === 'custom' ? period.from : daysBefore(today, parseInt(period.range, 10));
  const to = period.range === 'custom' ? period.to : daysBefore(today, 1);

  const params = useMemo((): AnalyticsParams | null => {
    if (view !== 'analytics') return null;
    const { mode } = filter;
    if (mode === 'realtime') return { mode };
    if (period.range === 'custom') return { mode, from, to };
    return { mode, range: period.range, from, to };
  }, [view, filter, period.range, from, to]);

  useEffect(() => {
    if (view !== 'analytics' || (filter.mode === 'history' && period.range === 'custom')) return;
    const untilMidnight = Date.parse(today) + 86400000 - Date.now();
    const timer = window.setTimeout(() => setFilter(current => ({ ...current })), untilMidnight);
    return () => window.clearTimeout(timer);
  }, [today, view, filter.mode, period.range]);

  useEffect(() => {
    if (!params) return;
    let cancelled = false;
    Promise.all([api.adminAnalytics.global(params), api.adminAnalytics.trend(params)])
      .then(([summary, trend]) => {
        if (!cancelled) setResult({ params, summary, trend });
      })
      .catch(error => {
        if (!cancelled) setFailure({ params, message: error instanceof Error ? error.message : 'Failed to load analytics' });
      });
    return () => { cancelled = true; };
  }, [params]);

  const data = result?.params === params ? result : undefined;
  const error = failure?.params === params ? failure.message : null;

  return (
    <TabbedPage id="dashboard" title="Dashboard" tabs={VIEWS} value={view} onChange={setView}>
      <div className="dashboard">
        {view === 'runtime' && <RuntimeWatermarks hours={runtimeHours} onHoursChange={setRuntimeHours} />}
        {view === 'llm' && <LlmOps hours={llmHours} onHoursChange={setLlmHours} />}
        {params && (
          <>
            <ModeTimeSelector filter={filter} from={from} to={to} latest={daysBefore(today, 1)} onChange={setFilter} loading={!data && !error} />
            {error ? (
              <div role="alert" className="dashboard-error">
                Could not load analytics. {error}
                <button type="button" onClick={() => setFilter({ ...filter })}>Retry</button>
              </div>
            ) : (
              <>
                <GlobalSummaryCards summary={data?.summary} />
                <div className="mt-4">
                  <GlobalTrendChart mode={params.mode} data={data?.trend ?? []} loading={!data} />
                </div>
                <section className="mt-4 rounded-lg border overflow-hidden" style={{ background: 'var(--color-bg-secondary)' }}>
                  <DimensionTabs active={activeTab} onChange={setActiveTab} />
                  <DimensionResults params={params} dimension={activeTab} sort={sort} onSort={setSort} />
                </section>
              </>
            )}
          </>
        )}
      </div>
    </TabbedPage>
  );
}

function daysBefore(utcDate: string, days: number) {
  const date = new Date(utcDate);
  date.setUTCDate(date.getUTCDate() - days);
  return date.toISOString().slice(0, 10);
}

interface DimensionResultsProps {
  params: AnalyticsParams;
  dimension: AnalyticsDimension;
  sort: string;
  onSort: (sort: string) => void;
}

interface DimensionResult {
  query: AnalyticsParams;
  data?: DimensionAnalytics;
  trends: Map<string, TrendPoint[]>;
  error?: string;
}

function DimensionResults({ params, dimension, sort, onSort }: DimensionResultsProps) {
  const query = useMemo(() => ({ ...params, sort, dimension }), [params, sort, dimension]);
  const [result, setResult] = useState<DimensionResult>();
  const [selection, setSelection] = useState<{ query: AnalyticsParams; key: string }>();
  const selectedKey = selection?.query === query ? selection.key : null;
  const current = result?.query === query ? result : null;

  useEffect(() => {
    let cancelled = false;
    async function load() {
      try {
        const data = await fetchDimension(dimension, query);
        if (cancelled) return;
        const keys = data.items.slice(0, 5).map(item => item.key);
        const trends = await fetchSparklines(dimension, query, keys);
        if (!cancelled) setResult({ query, data, trends });
      } catch (error) {
        if (!cancelled) setResult({ query, trends: new Map(), error: error instanceof Error ? error.message : 'Failed to load rankings' });
      }
    }
    void load();
    return () => { cancelled = true; };
  }, [dimension, query]);

  if (current?.error) return <div className="dashboard-error" role="alert">{current.error}</div>;
  if (!current) return <div role="status" className="py-12 text-center text-sm">Loading rankings…</div>;

  return (
    <>
      <DimensionTable items={current.data?.items ?? []} dimension={dimension} sparklines={current.trends}
        sort={sort} onSort={onSort} onSelect={key => setSelection({ query, key })} selectedKey={selectedKey} loading={false} />
      {current.trends.size > 0 && (
        <div className="border-t">
          <h3 className="px-4 py-2 border-b text-sm font-semibold">Top 5 Trend</h3>
          <DimensionTrendChart mode={params.mode} dimension={dimension} trends={current.trends} loading={false} />
        </div>
      )}
      {selectedKey && (
        <DimensionDetail key={selectedKey} item={selectedKey} dimension={dimension} params={params}
          initial={current.trends.get(selectedKey)} onClose={() => setSelection(undefined)} />
      )}
    </>
  );
}

function DimensionDetail({ item, dimension, params, initial, onClose }: {
  item: string;
  dimension: AnalyticsDimension;
  params: AnalyticsParams;
  initial?: TrendPoint[];
  onClose: () => void;
}) {
  const [points, setPoints] = useState(initial);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    if (initial) return;
    let cancelled = false;
    api.adminAnalytics.dimensionTrend(dimension, { ...params, keys: item })
      .then(data => { if (!cancelled) setPoints(data); })
      .catch(() => { if (!cancelled) setFailed(true); });
    return () => { cancelled = true; };
  }, [dimension, initial, item, params]);

  return (
    <div className="border-t">
      <div className="px-4 py-2 flex items-center justify-between gap-3">
        <h3 className="text-sm font-semibold">{item} — Detail</h3>
        <button type="button" onClick={onClose} className="text-xs font-medium cursor-pointer" style={{ color: 'var(--color-primary)' }}>Close</button>
      </div>
      {failed ? <p role="alert" className="dashboard-error">Could not load this trend.</p> : (
        <DimensionTrendChart mode={params.mode} dimension={dimension} trends={new Map([[item, points ?? []]])} loading={!points} />
      )}
    </div>
  );
}

async function fetchDimension(dim: AnalyticsDimension, params: AnalyticsParams): Promise<DimensionAnalytics> {
  switch (dim) {
    case 'source': return api.adminAnalytics.bySource(params);
    case 'agent': return api.adminAnalytics.byAgent(params);
    case 'user': return api.adminAnalytics.byUser(params);
    case 'provider': return api.adminAnalytics.byProvider(params);
    case 'model': return api.adminAnalytics.byModel(params);
    default: return api.adminAnalytics.bySource(params);
  }
}

async function fetchSparklines(dim: AnalyticsDimension, params: AnalyticsParams, keys: string[]): Promise<Map<string, TrendPoint[]>> {
  if (keys.length === 0) return new Map();
  try {
    const data = await api.adminAnalytics.dimensionTrend(dim, { ...params, keys: keys.join(',') });
    const map = new Map<string, TrendPoint[]>();
    for (const point of data) {
      const points = map.get(point.key) || [];
      points.push(point);
      map.set(point.key, points);
    }
    return map;
  } catch {
    return new Map();
  }
}

import { useMemo, useRef, useState } from 'react';
import { CalendarDays } from 'lucide-react';
import {
  CartesianGrid,
  Legend,
  Line,
  LineChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { api, type LlmMetrics, type LlmModelMetrics } from '../../../api/client';
import { formatCompact } from '../../traces/traceViewModel';
import LlmRangePicker from './LlmRangePicker';
import { customBucketFor, defaultCustomDraft, toLocalInputValue, type CustomDraft } from './llmRangeInput';
import MonitorToolbar from './MonitorToolbar';
import { MONITOR_RANGES, useMonitorData, type MonitorProps } from './useMonitorData';

const EMPTY_POINTS: LlmMetrics['points'] = [];
const EMPTY_MODELS: LlmMetrics['models'] = [];

interface LlmPresetRange {
  kind: 'preset';
  hours: number;
  minutes: number;
  bucket: number;
}

interface LlmCustomRange {
  kind: 'custom';
  from: string;
  to: string;
  minutes: number;
  bucket: number;
}

type LlmRange = LlmPresetRange | LlmCustomRange;

const LLM_PRESETS: LlmPresetRange[] = MONITOR_RANGES.map(range => ({
  kind: 'preset',
  hours: range.hours,
  minutes: range.hours * 60,
  bucket: range.llmBucket,
}));

function resolveLlmPreset(hours: number) {
  return LLM_PRESETS.find(option => option.hours === hours) ?? LLM_PRESETS[1];
}

function loadMetrics(range: LlmRange) {
  if (range.kind === 'preset') {
    return api.adminAnalytics.llmMetrics({ minutes: range.minutes, bucketMinutes: range.bucket });
  }
  return api.adminAnalytics.llmMetrics({ from: range.from, to: range.to, bucketMinutes: range.bucket });
}

function formatWindowTime(iso: string) {
  const date = new Date(iso);
  const pad = (value: number) => String(value).padStart(2, '0');
  const year = date.getFullYear() === new Date().getFullYear() ? '' : `${date.getFullYear()}-`;
  return `${year}${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

/**
 * LLM operations view: request/token throughput per minute, time spent inside LLM calls
 * (TTFT / reasoning / answer streaming), and per-model latency metrics.
 * The numbers come from the raw LLM spans (trace retention window), not the billing rollups, so this
 * is live operational health rather than history.
 */
export default function LlmOps(props: MonitorProps) {
  const [custom, setCustom] = useState<LlmCustomRange | null>(null);
  const [editing, setEditing] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const range: LlmRange = custom ?? resolveLlmPreset(props.hours);
  const { data, loading, updatedAt, error, refresh } = useMonitorData(range, loadMetrics, 'Failed to load LLM metrics', custom == null);
  const bucket = data?.bucketMinutes ?? range.bucket;

  function selectPreset(hours: number) {
    setEditing(false);
    setCustom(null);
    props.onHoursChange(hours);
  }

  function closePicker() {
    setEditing(false);
    trigger.current?.focus();
  }

  function applyCustom(from: string, to: string) {
    const fromMs = new Date(from).getTime();
    const toMs = new Date(to).getTime();
    const minutes = Math.max(1, Math.round((toMs - fromMs) / 60_000));
    setEditing(false);
    setCustom({
      kind: 'custom',
      from: new Date(fromMs).toISOString(),
      to: new Date(toMs).toISOString(),
      minutes,
      bucket: customBucketFor(minutes),
    });
    trigger.current?.focus();
  }

  const draft: CustomDraft = custom
    ? { from: toLocalInputValue(new Date(custom.from)), to: toLocalInputValue(new Date(custom.to)) }
    : defaultCustomDraft();
  const customControl = {
    active: custom != null,
    summary: custom ? `${formatWindowTime(custom.from)} – ${formatWindowTime(custom.to)}` : '',
    action: (
      <>
        <button
          ref={trigger}
          type="button"
          aria-pressed={custom != null}
          aria-haspopup="dialog"
          aria-expanded={editing}
          onClick={() => setEditing(!editing)}
        >
          <CalendarDays size={14} aria-hidden="true" />Custom
        </button>
        {editing && (
          <LlmRangePicker
            initialFrom={draft.from}
            initialTo={draft.to}
            trigger={trigger}
            onCancel={closePicker}
            onDismiss={() => setEditing(false)}
            onApply={applyCustom}
          />
        )}
      </>
    ),
  };
  return (
    <>
      <MonitorToolbar {...props} onHoursChange={selectPreset} loading={loading} updatedAt={updatedAt} error={error}
        refresh={refresh} bucket={bucket} custom={customControl} />
      {!data && loading && (
        <p role="status" className="text-sm mt-6" style={{ color: 'var(--color-text-secondary)' }}>Loading LLM metrics…</p>
      )}
      {data && <Metrics metrics={data} bucket={bucket} windowMinutes={data.windowMinutes ?? range.minutes} />}
    </>
  );
}

function Metrics({ metrics, bucket, windowMinutes }: { metrics: LlmMetrics; bucket: number; windowMinutes: number }) {
  const points = metrics.points ?? EMPTY_POINTS;
  const models = metrics.models ?? EMPTY_MODELS;

  const chartData = useMemo(
    () => points.map(point => {
      const cacheHitPct = cacheHitPercent(point.cachedTokens, point.inputTokens);
      return {
        label: formatTime(point.bucketStart),
        rpm: round(point.calls / bucket),
        errors: round(point.errors / bucket),
        inputTpm: round(point.inputTokens / bucket),
        outputTpm: round(point.outputTokens / bucket),
        cachedTpm: round(point.cachedTokens / bucket),
        cacheHitPct: cacheHitPct != null ? round(cacheHitPct) : null,
        waitSec: round(point.ttftMs / bucket / 1000),
        thinkSec: round(point.thinkMs / bucket / 1000),
        answerSec: round(Math.max(0, point.streamMs - point.thinkMs) / bucket / 1000),
      };
    }),
    [points, bucket],
  );

  const totals = useMemo(() => {
    let calls = 0;
    let errors = 0;
    let inputTokens = 0;
    let outputTokens = 0;
    let cachedTokens = 0;
    let ttftWeighted = 0;
    let ttftCalls = 0;
    let callMs = 0;
    let ttftMs = 0;
    let streamMs = 0;
    let thinkMs = 0;
    for (const model of models) {
      calls += model.calls;
      errors += model.errors;
      inputTokens += model.inputTokens;
      outputTokens += model.outputTokens;
      cachedTokens += model.cachedTokens;
      callMs += model.totalDurationMs;
      ttftMs += model.totalTtftMs;
      streamMs += model.totalStreamMs;
      thinkMs += model.totalThinkMs;
      if (model.avgTtftMs != null && model.callsWithTtft > 0) {
        ttftWeighted += model.avgTtftMs * model.callsWithTtft;
        ttftCalls += model.callsWithTtft;
      }
    }
    return {
      calls,
      errors,
      inputTokens,
      outputTokens,
      cachedTokens,
      avgTtftMs: ttftCalls > 0 ? ttftWeighted / ttftCalls : null,
      ttftCalls,
      callMs,
      ttftMs,
      streamMs,
      thinkMs,
    };
  }, [models]);

  const windowMs = windowMinutes * 60_000;

  return (
    <>
      <section className="grid gap-3 @min-[420px]:grid-cols-2 @min-[860px]:grid-cols-3">
        <StatCard label="Requests" value={formatCompact(totals.calls)}
          hint={`${formatRate(totals.calls / windowMinutes)} req/min avg`} />
        <StatCard label="Tokens" value={formatCompact(totals.inputTokens + totals.outputTokens)}
          hint={`${formatRate((totals.inputTokens + totals.outputTokens) / windowMinutes)} tok/min avg`} />
        <StatCard label="Cache hit" value={formatCacheHit(totals.cachedTokens, totals.inputTokens)}
          hint={`${formatCompact(totals.cachedTokens)} cached of ${formatCompact(totals.inputTokens)} input tokens`} />
        <StatCard label="Error rate" value={totals.calls > 0 ? `${((totals.errors / totals.calls) * 100).toFixed(1)}%` : '—'}
          hint={`${formatCompact(totals.errors)} failed calls`} />
        <StatCard label="Avg TTFT" value={totals.avgTtftMs != null ? formatMs(totals.avgTtftMs) : '—'}
          hint={totals.ttftCalls > 0 ? `${formatCompact(totals.ttftCalls)} measured calls` : 'not measured in this window yet'} />
        <StatCard label="LLM time" value={formatTimeSpent(totals.callMs)}
          hint={`${formatShare(totals.callMs, windowMs)} of window wall time · ${formatPerCall(totals.callMs, totals.calls)} avg/call`} />
        <StatCard label="Streaming time" value={formatTimeSpent(totals.streamMs)}
          hint={`reasoning ${formatTimeSpent(totals.thinkMs)} · answer ${formatTimeSpent(Math.max(0, totals.streamMs - totals.thinkMs))}`} />
      </section>

      {points.length === 0 ? (
        <p className="text-sm mt-6" style={{ color: 'var(--color-text-secondary)' }}>
          No LLM calls recorded in this window.
        </p>
      ) : (
        <div className="grid gap-4 @min-[960px]:grid-cols-2">
          <ChartCard title="Requests per minute" hint="LLM calls per minute, with failed calls split out">
            <LineChart data={chartData} margin={{ top: 5, right: 10, left: 0, bottom: 0 }}>
              <CartesianGrid strokeDasharray="3 3" stroke="var(--color-border)" />
              <XAxis dataKey="label" tick={{ fontSize: 11 }} />
              <YAxis tick={{ fontSize: 11 }} tickFormatter={formatAxis} />
              <Tooltip />
              <Legend wrapperStyle={{ fontSize: 12 }} />
              <Line type="monotone" dataKey="rpm" name="requests/min" stroke="#3b82f6" dot={false} />
              <Line type="monotone" dataKey="errors" name="errors/min" stroke="#dc2626" dot={false} />
            </LineChart>
          </ChartCard>

          <ChartCard title="Tokens per minute" hint="input, output and cached prompt tokens per minute">
            <LineChart data={chartData} margin={{ top: 5, right: 10, left: 0, bottom: 0 }}>
              <CartesianGrid strokeDasharray="3 3" stroke="var(--color-border)" />
              <XAxis dataKey="label" tick={{ fontSize: 11 }} />
              <YAxis tick={{ fontSize: 11 }} tickFormatter={formatAxis} />
              <Tooltip />
              <Legend wrapperStyle={{ fontSize: 12 }} />
              <Line type="monotone" dataKey="inputTpm" name="input tok/min" stroke="#8b5cf6" dot={false} />
              <Line type="monotone" dataKey="outputTpm" name="output tok/min" stroke="#22c55e" dot={false} />
              <Line type="monotone" dataKey="cachedTpm" name="cached tok/min" stroke="#14b8a6" dot={false} />
            </LineChart>
          </ChartCard>

          <ChartCard title="Cache hit rate" hint="cached prompt tokens as a percentage of input tokens per bucket">
            <LineChart data={chartData} margin={{ top: 5, right: 10, left: 0, bottom: 0 }}>
              <CartesianGrid strokeDasharray="3 3" stroke="var(--color-border)" />
              <XAxis dataKey="label" tick={{ fontSize: 11 }} />
              <YAxis domain={[0, 100]} tick={{ fontSize: 11 }} tickFormatter={formatPercentAxis} />
              <Tooltip formatter={value => formatPercentTooltip(value)} />
              <Legend wrapperStyle={{ fontSize: 12 }} />
              <Line type="monotone" dataKey="cacheHitPct" name="cache hit" stroke="#14b8a6" dot={false} />
            </LineChart>
          </ChartCard>

          <ChartCard title="LLM time per minute" hint="call-seconds per minute, split into waiting for the first token, reasoning and answer streaming">
            <LineChart data={chartData} margin={{ top: 5, right: 10, left: 0, bottom: 0 }}>
              <CartesianGrid strokeDasharray="3 3" stroke="var(--color-border)" />
              <XAxis dataKey="label" tick={{ fontSize: 11 }} />
              <YAxis tick={{ fontSize: 11 }} tickFormatter={formatAxis} />
              <Tooltip formatter={(value) => `${typeof value === 'number' ? value : Number(value)}s`} />
              <Legend wrapperStyle={{ fontSize: 12 }} />
              <Line type="monotone" dataKey="waitSec" name="wait (TTFT)" stroke="#f59e0b" dot={false} />
              <Line type="monotone" dataKey="thinkSec" name="reasoning" stroke="#8b5cf6" dot={false} />
              <Line type="monotone" dataKey="answerSec" name="answer stream" stroke="#22c55e" dot={false} />
            </LineChart>
          </ChartCard>
        </div>
      )}

      <section className="rounded-xl border mt-6 overflow-hidden" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
        <div className="p-4 border-b" style={{ borderColor: 'var(--color-border)' }}>
          <h3 className="font-semibold text-sm">Per-model metrics</h3>
          <p className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
            TTFT is measured from the provider request to the first token (reasoning or answer). Out tok/s and TPOT are the median
            decode speed and its per-token time over the whole generation window — every output token counts, including reasoning
            and tool-call JSON (windows under 200 ms ignored).
            Time is the full request-to-last-token span; hover it for the wait/reasoning/answer split.
            Cache hit is cached prompt tokens over input tokens; hover it for the token counts.
            Hover a value for the weighted average and p95.
          </p>
        </div>
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead>
              <tr className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                <Th label="Model" align="left" />
                <Th label="Calls" />
                <Th label="Errors" />
                <Th label="TTFT avg" />
                <Th label="TTFT p95" />
                <Th label="Latency p50" />
                <Th label="Latency p95" />
                <Th label="Time" />
                <Th label="Out tok/s" />
                <Th label="TPOT ms/tok" />
                <Th label="In / Out tokens" />
                <Th label="Cache hit" />
                <Th label="Cost" />
              </tr>
            </thead>
            <tbody>
              {models.map(model => (
                <tr key={model.model} className="border-t" style={{ borderColor: 'var(--color-border)' }}>
                  <Td align="left">
                    <span className="font-medium" title={model.model}>{model.model}</span>
                  </Td>
                  <Td>{formatCompact(model.calls)}</Td>
                  <Td>{model.errors > 0
                    ? <span style={{ color: 'var(--color-danger, #dc2626)' }}>{formatCompact(model.errors)} ({((model.errors / model.calls) * 100).toFixed(1)}%)</span>
                    : '0'}</Td>
                  <Td>{formatModelTtft(model, model.avgTtftMs)}</Td>
                  <Td>{formatModelTtft(model, model.p95TtftMs)}</Td>
                  <Td>{formatMsOrDash(model.p50DurationMs)}</Td>
                  <Td>{formatMsOrDash(model.p95DurationMs)}</Td>
                  <Td>
                    <span title={timeBreakdownTitle(model)}>{formatTimeSpent(model.totalDurationMs)}</span>
                    {totals.callMs > 0 && (
                      <span className="text-xs ml-1" style={{ color: 'var(--color-text-tertiary)' }}>
                        {((model.totalDurationMs / totals.callMs) * 100).toFixed(0)}%
                      </span>
                    )}
                  </Td>
                  <Td><span title={outputSpeedTitle(model)}>{formatTps(model.p50OutputTokensPerSecond)}</span></Td>
                  <Td><span title={tpotTitle(model)}>{formatTpot(model.p50TpotMs)}</span></Td>
                  <Td>{formatCompact(model.inputTokens)} / {formatCompact(model.outputTokens)}</Td>
                  <Td>
                    <span title={cacheHitTitle(model)}>{formatCacheHit(model.cachedTokens, model.inputTokens)}</span>
                  </Td>
                  <Td>${model.costUsd.toFixed(2)}</Td>
                </tr>
              ))}
              {models.length === 0 && (
                <tr>
                  <td colSpan={13} className="px-4 py-6 text-center text-sm" style={{ color: 'var(--color-text-secondary)' }}>
                    No LLM calls recorded in this window.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>
      </section>
    </>
  );
}

function StatCard({ label, value, hint }: { label: string; value: string; hint: string }) {
  return (
    <div className="rounded-lg border p-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
      <div className="text-xs font-semibold" style={{ color: 'var(--color-text-secondary)' }}>{label}</div>
      <div className="text-2xl font-bold mt-2">{value}</div>
      <div className="text-xs mt-1" style={{ color: 'var(--color-text-tertiary)' }}>{hint}</div>
    </div>
  );
}

function ChartCard({ title, hint, children }: { title: string; hint: string; children: React.ReactElement }) {
  return (
    <section className="rounded-xl border mt-6" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
      <div className="p-4 border-b" style={{ borderColor: 'var(--color-border)' }}>
        <h3 className="font-semibold text-sm">{title}</h3>
        <p className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>{hint}</p>
      </div>
      <div className="p-4" style={{ height: 240 }}>
        <ResponsiveContainer width="100%" height="100%">
          {children}
        </ResponsiveContainer>
      </div>
    </section>
  );
}

function Th({ label, align = 'right' }: { label: string; align?: 'left' | 'right' }) {
  return (
    <th className="px-3 py-2 font-medium" style={{ textAlign: align, whiteSpace: 'nowrap' }}>{label}</th>
  );
}

function Td({ children, align = 'right' }: { children: React.ReactNode; align?: 'left' | 'right' }) {
  return (
    <td className="px-3 py-2 whitespace-nowrap" style={{ textAlign: align }}>{children}</td>
  );
}

// a model that recorded no TTFT at all (older traffic) shows "—" instead of a lone dash per bucket
function formatModelTtft(model: LlmModelMetrics, value: number | null) {
  if (model.callsWithTtft === 0) return '—';
  return formatMsOrDash(value);
}

function formatMsOrDash(value: number | null) {
  return value != null ? formatMs(value) : '—';
}

function formatTps(value: number | null) {
  return value != null ? value.toFixed(1) : '—';
}

function outputSpeedTitle(model: LlmModelMetrics) {
  if (model.p50OutputTokensPerSecond == null) {
    return 'no call in this window had a decode window of at least 200 ms';
  }
  return `output tokens/s over the whole generation window · p50 ${formatTps(model.p50OutputTokensPerSecond)}`
    + ` · weighted avg ${formatTps(model.avgOutputTokensPerSecond)}`
    + ` · p95 ${formatTps(model.p95OutputTokensPerSecond)}`
    + ` · ${formatCompact(model.callsWithDecode)} measured calls`;
}

function formatTpot(value: number | null) {
  return value != null ? value.toFixed(1) : '—';
}

function tpotTitle(model: LlmModelMetrics) {
  if (model.p50TpotMs == null) {
    return 'no call in this window had a decode window of at least 200 ms';
  }
  return `decode time per output token · p50 ${formatTpot(model.p50TpotMs)} ms`
    + ` · weighted avg ${formatTpot(model.avgTpotMs)} ms`
    + ` · p95 ${formatTpot(model.p95TpotMs)} ms`
    + ` · ${formatCompact(model.callsWithDecode)} measured calls`;
}

function formatMs(value: number) {
  if (value < 1000) return `${Math.round(value)} ms`;
  return `${(value / 1000).toFixed(1)} s`;
}

function formatTimeSpent(ms: number) {
  if (!Number.isFinite(ms) || ms <= 0) return '0';
  if (ms < 1000) return `${Math.round(ms)} ms`;
  const seconds = ms / 1000;
  if (seconds < 60) return `${seconds.toFixed(seconds < 10 ? 1 : 0)} s`;
  const minutes = seconds / 60;
  if (minutes < 60) return `${minutes.toFixed(minutes < 10 ? 1 : 0)} m`;
  const hours = minutes / 60;
  if (hours < 24) return `${hours.toFixed(hours < 10 ? 1 : 0)} h`;
  return `${(hours / 24).toFixed(1)} d`;
}

function formatShare(part: number, whole: number) {
  if (!Number.isFinite(part) || !Number.isFinite(whole) || whole <= 0) return '—';
  return `${((part / whole) * 100).toFixed(1)}%`;
}

function formatPerCall(totalMs: number, calls: number) {
  if (!calls) return '—';
  return formatMs(totalMs / calls);
}

function timeBreakdownTitle(model: LlmModelMetrics) {
  return `total ${formatTimeSpent(model.totalDurationMs)}`
    + ` · wait ${formatTimeSpent(model.totalTtftMs)}`
    + ` · reasoning ${formatTimeSpent(model.totalThinkMs)}`
    + ` · answer ${formatTimeSpent(Math.max(0, model.totalStreamMs - model.totalThinkMs))}`;
}

function formatRate(value: number) {
  if (!Number.isFinite(value)) return '0';
  if (value >= 100) return formatCompact(Math.round(value));
  return value.toFixed(1);
}

function formatAxis(value: number) {
  return formatCompact(Math.round(value));
}

function formatPercentAxis(value: number) {
  return `${Math.round(value)}%`;
}

function formatPercentTooltip(value: unknown) {
  const numeric = Number(value);
  return value != null && Number.isFinite(numeric) ? `${numeric}%` : '—';
}

function cacheHitPercent(cachedTokens: number, inputTokens: number) {
  if (!inputTokens || inputTokens <= 0) return null;
  return Math.min(100, (Math.max(0, cachedTokens) / inputTokens) * 100);
}

function formatCacheHit(cachedTokens: number, inputTokens: number) {
  const percent = cacheHitPercent(cachedTokens, inputTokens);
  return percent != null ? `${percent.toFixed(1)}%` : '—';
}

function cacheHitTitle(model: LlmModelMetrics) {
  if (model.inputTokens <= 0) return 'no input tokens recorded for this model in this window';
  return `cached ${formatCompact(model.cachedTokens)} of ${formatCompact(model.inputTokens)} input tokens`;
}

function round(value: number) {
  return Math.round(value * 10) / 10;
}

function formatTime(iso?: string) {
  if (!iso) return '';
  const date = new Date(iso);
  const pad = (value: number) => String(value).padStart(2, '0');
  return `${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

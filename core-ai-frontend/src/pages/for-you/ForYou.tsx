import { lazy, Suspense, useEffect, useState, type MouseEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  ComposedChart,
  Bar,
  Line,
  XAxis,
  YAxis,
  CartesianGrid,
  Tooltip,
  ResponsiveContainer,
} from 'recharts';
import {
  Circle,
  FileText,
  Files,
  Globe,
  Image as ImageIcon,
  MessageCircle,
  Plus,
  RefreshCw,
  Trash2,
  Zap,
  Calendar,
} from 'lucide-react';
import { api } from '../../api/client';
import type { ForYouDashboard, ForYouFile, ForYouMediaBucket, ForYouReport, ForYouTodo, ForYouTokenUsage } from '../../api/client';
import { useAuth } from '../../api/auth';
import { useCapabilities } from '../../api/capabilities';
import NewYearBanner from '../../components/new-year/NewYearBanner';
import { useNewYearTheme } from '../../components/new-year/useNewYearTheme';
import YearReviewEntry from '../year-review/YearReviewEntry';
import PinnedReportsSection from '../reports/PinnedReportsSection';
import type { ArtifactSpec } from '../chat/components/artifactTypes';
import MediaUsageStrip, {
  formatImageUsage,
  formatMediaCost,
  formatVideoUsage,
  hasMediaActivity,
} from './MediaUsageStrip';

type RangeMode = 'yesterday' | '7d' | '30d' | 'custom';

const ArtifactDrawer = lazy(() => import('../chat/components/ArtifactDrawer'));

export default function ForYou() {
  const { user } = useAuth();
  const caps = useCapabilities();
  const { on: newYear } = useNewYearTheme();
  const displayName = user ? (user.name || user.userId) : undefined;
  const navigate = useNavigate();
  const [dashboard, setDashboard] = useState<ForYouDashboard | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [activeArtifact, setActiveArtifact] = useState<ArtifactSpec | null>(null);
  const [tokenRange, setTokenRange] = useState<RangeMode>('7d');
  const [customFrom, setCustomFrom] = useState('');
  const [customTo, setCustomTo] = useState('');
  const [usageRevision, setUsageRevision] = useState(0);
  const [usageState, setUsageState] = useState<{
    key: string;
    data: ForYouTokenUsage | null;
    error: string | null;
  }>({ key: '', data: null, error: null });

  const [newTodoTitle, setNewTodoTitle] = useState('');
  const [addingTodo, setAddingTodo] = useState(false);

  const handleTokenRangeChange = (r: RangeMode) => {
    setTokenRange(r);
    if (r === 'custom') {
      // default to the same UTC window as the 7d preset so the date fields open pre-filled
      setCustomFrom(utcDateStr(6));
      setCustomTo(utcDateStr(0));
    } else {
      setCustomFrom('');
      setCustomTo('');
    }
  };

  const loadDashboard = () => {
    setLoading(true);
    setError(null);
    api.forYou.dashboard()
      .then(setDashboard)
      .catch(err => setError(err instanceof Error ? err.message : 'Failed to load'))
      .finally(() => setLoading(false));
  };

  useEffect(() => { loadDashboard(); }, []);

  const usageRequestKey = tokenRange === 'custom'
    ? (customFrom && customTo && customFrom <= customTo ? `custom:${customFrom}:${customTo}:${usageRevision}` : '')
    : `${tokenRange}:${usageRevision}`;

  useEffect(() => {
    if (!usageRequestKey) {
      return;
    }
    let cancelled = false;
    const req = tokenRange === 'custom'
      ? api.forYou.tokenUsage(undefined, customFrom, customTo)
      : api.forYou.tokenUsage(tokenRange);
    req
      .then(data => {
        if (!cancelled) setUsageState({ key: usageRequestKey, data, error: null });
      })
      .catch(err => {
        if (!cancelled) {
          setUsageState({
            key: usageRequestKey,
            data: null,
            error: err instanceof Error ? err.message : 'Failed to load usage data',
          });
        }
      });
    return () => { cancelled = true; };
  }, [customFrom, customTo, tokenRange, usageRequestKey]);

  const tokenLoading = Boolean(usageRequestKey) && usageState.key !== usageRequestKey;
  const tokenUsage = usageState.error && usageState.key === usageRequestKey ? null : usageState.data;
  const tokenError = usageState.key === usageRequestKey ? usageState.error : null;

  const addTodo = async () => {
    if (!newTodoTitle.trim()) return;
    setAddingTodo(true);
    try {
      await api.forYou.createTodo({ title: newTodoTitle.trim(), priority: 'MEDIUM' });
      setNewTodoTitle('');
      loadDashboard();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to add todo');
    } finally { setAddingTodo(false); }
  };

  const toggleTodo = async (todo: ForYouTodo) => {
    try {
      await api.forYou.updateTodo(todo.id, { completed: !todo.completed });
      loadDashboard();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to update');
    }
  };

  const deleteTodo = async (id: string) => {
    try { await api.forYou.deleteTodo(id); loadDashboard(); }
    catch (err) { setError(err instanceof Error ? err.message : 'Failed to delete'); }
  };

  const formatTime = (iso: string | null | undefined) => {
    if (!iso) return '';
    const d = new Date(iso);
    const now = Date.now();
    const diffMins = Math.floor((now - d.getTime()) / 60000);
    if (diffMins < 1) return 'just now';
    if (diffMins < 60) return `${diffMins}m ago`;
    const diffHours = Math.floor(diffMins / 60);
    if (diffHours < 24) return `${diffHours}h ago`;
    const diffDays = Math.floor(diffHours / 24);
    if (diffDays < 7) return `${diffDays}d ago`;
    return d.toLocaleDateString();
  };

  const priorityBadge = (p: string | null | undefined) => {
    const colors: Record<string, { bg: string; color: string }> = {
      HIGH: { bg: '#fee2e2', color: '#dc2626' },
      MEDIUM: { bg: '#fef3c7', color: '#d97706' },
      LOW: { bg: '#dcfce7', color: '#16a34a' },
    };
    const c = colors[p || ''] || { bg: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' };
    return { background: c.bg, color: c.color };
  };

  const sessions = dashboard?.recent_sessions ?? [];
  const reports = dashboard?.recent_reports ?? [];
  const files = dashboard?.recent_files ?? [];
  const todos = dashboard?.active_todos ?? [];

  const fileSpecs: ArtifactSpec[] = files.map(f => ({
    kind: 'file',
    title: f.file_name,
    fileId: f.id,
    fileName: f.file_name,
    contentType: f.content_type,
    size: f.size,
  }));

  const reportSpecs: ArtifactSpec[] = reports.map(r => ({
    kind: 'markdown',
    title: r.title,
    content: r.content || '',
    language: 'markdown',
  }));

  const artifactSpecs = [...fileSpecs, ...reportSpecs].sort((a, b) => {
    const ta = a.kind === 'file' ? (files.find(x => x.id === a.fileId)?.created_at ?? '') : (reports.find(x => x.title === a.title)?.updated_at ?? reports.find(x => x.title === a.title)?.created_at ?? '');
    const tb = b.kind === 'file' ? (files.find(x => x.id === b.fileId)?.created_at ?? '') : (reports.find(x => x.title === b.title)?.updated_at ?? reports.find(x => x.title === b.title)?.created_at ?? '');
    return new Date(tb).getTime() - new Date(ta).getTime();
  });

  const visibleArtifacts = artifactSpecs.slice(0, 6);

  return (
    <div className="flex h-full">
      {/* Main content area */}
      <div className="flex-1 min-w-0 overflow-auto">
        <div className="p-6 max-w-5xl mx-auto">
          {/* Header */}
      {newYear ? <NewYearBanner name={displayName} /> : (
        <>
          <div className="mb-8">
            <h1 className="text-2xl font-semibold">
              For You{displayName ? `, ${displayName}` : ''}
            </h1>
            <p className="text-sm mt-1" style={{ color: 'var(--color-text-secondary)' }}>
              Your work, files, and tasks — all in one place
            </p>
          </div>
          <YearReviewEntry />
        </>
      )}

      {caps.datasetReports && <PinnedReportsSection />}

      {/* ── Usage & Cost (always on top) ── */}
      {!loading && (
        <TokenUsageSection
          tokenUsage={tokenUsage}
          tokenLoading={tokenLoading}
          tokenError={tokenError}
          onRetry={() => setUsageRevision(prev => prev + 1)}
          tokenRange={tokenRange}
          onRangeChange={handleTokenRangeChange}
          customFrom={customFrom}
          customTo={customTo}
          onCustomFromChange={setCustomFrom}
          onCustomToChange={setCustomTo}
        />
      )}

      {error && (
        <div className="mb-4 rounded-lg border px-4 py-3 text-sm flex items-center justify-between gap-3"
          style={{ background: '#fef2f2', borderColor: '#fecaca', color: '#b91c1c' }}>
          <span>{error}</span>
          <button onClick={loadDashboard}
            className="inline-flex items-center gap-1.5 px-2 py-1 rounded-md border cursor-pointer"
            style={{ borderColor: '#fecaca', background: '#fff' }}>
            <RefreshCw size={14} /> Retry
          </button>
        </div>
      )}

      {loading && (
        <div className="grid gap-3 mb-6 grid-cols-3">
          {Array.from({ length: 6 }).map((_, i) => (
            <div key={i} className="rounded-lg border p-3 animate-pulse"
              style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <div className="flex items-start gap-2.5">
                <div className="w-7 h-7 rounded shrink-0" style={{ background: 'var(--color-bg-tertiary)' }} />
                <div className="flex-1 min-w-0">
                  <div className="h-3 w-24 rounded mb-2" style={{ background: 'var(--color-bg-tertiary)' }} />
                  <div className="h-2.5 w-16 rounded mb-2" style={{ background: 'var(--color-bg-tertiary)' }} />
                  <div className="h-2.5 w-12 rounded" style={{ background: 'var(--color-bg-tertiary)' }} />
                </div>
              </div>
            </div>
          ))}
        </div>
      )}

      {dashboard && !loading && (
        <>
          {/* ── Section 1: Recent (card grid) ── */}
          {visibleArtifacts.length > 0 && (
            <section className="mb-6">
              <h2 className="text-base font-semibold mb-3">Recent</h2>
              <div className="grid grid-cols-3 gap-3">
                {visibleArtifacts.map(spec => (
                  <ArtifactGridCard
                    key={spec.kind === 'file' ? `file-${spec.fileId}` : `report-${spec.title}`}
                    spec={spec}
                    file={spec.kind === 'file' ? (files.find(f => f.id === spec.fileId) ?? null) : null}
                    report={spec.kind === 'markdown' ? (reports.find(r => r.title === spec.title) ?? null) : null}
                    onClick={() => setActiveArtifact(spec)}
                  />
                ))}
              </div>
            </section>
          )}

          {/* ── Section 2: Recent Chats ── */}
          {sessions.length > 0 && (
            <section className="mb-6">
              <h2 className="text-base font-semibold mb-3">Continue where you left off</h2>
              <div className="rounded-lg border overflow-hidden"
                style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
                {sessions.map(s => (
                  <div key={s.id}
                    onClick={() => navigate(`/chat?sessionId=${encodeURIComponent(s.id)}`)}
                    className="px-4 py-3 border-b last:border-b-0 flex items-center gap-3 cursor-pointer hover:bg-[var(--color-bg-tertiary)]"
                    style={{ borderColor: 'var(--color-border)' }}>
                    <MessageCircle size={16} style={{ color: 'var(--color-text-secondary)' }} />
                    <div className="min-w-0 flex-1">
                      <div className="text-sm font-medium truncate">{s.title || 'Untitled chat'}</div>
                      <div className="text-xs mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
                        {s.message_count ?? 0} messages · {formatTime(s.last_message_at || s.created_at)}
                      </div>
                    </div>
                  </div>
                ))}
              </div>
            </section>
          )}

          {/* ── Section 3: Tasks ── */}
          {todos.length > 0 && (
            <section className="mb-6">
              <h2 className="text-base font-semibold mb-3">
                Tasks
                <span className="ml-2 text-xs font-normal" style={{ color: 'var(--color-text-secondary)' }}>
                  {dashboard.active_todo_count} active · {dashboard.todo_count - dashboard.active_todo_count} done
                </span>
              </h2>
              <div className="rounded-lg border overflow-hidden"
                style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
                <div className="px-4 py-3 border-b flex items-center gap-2"
                  style={{ borderColor: 'var(--color-border)' }}>
                  <input
                    type="text" placeholder="Add a new task..."
                    value={newTodoTitle} onChange={e => setNewTodoTitle(e.target.value)}
                    onKeyDown={e => e.key === 'Enter' && addTodo()}
                    className="flex-1 px-3 py-2 rounded-lg border text-sm"
                    style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                  />
                  <button onClick={addTodo} disabled={addingTodo || !newTodoTitle.trim()}
                    className="px-3 py-2 rounded-lg text-sm font-medium cursor-pointer shrink-0"
                    style={{
                      background: newTodoTitle.trim() ? 'var(--color-primary)' : 'var(--color-bg-tertiary)',
                      color: newTodoTitle.trim() ? '#fff' : 'var(--color-text-secondary)',
                    }}>
                    <Plus size={16} />
                  </button>
                </div>
                <div>
                  {todos.map(todo => (
                    <div key={todo.id}
                      className="px-4 py-2.5 border-b last:border-b-0 flex items-center gap-3 group"
                      style={{ borderColor: 'var(--color-border)' }}>
                      <button onClick={() => toggleTodo(todo)}
                        className="shrink-0 cursor-pointer" style={{ color: 'var(--color-text-secondary)' }}>
                        <Circle size={18} />
                      </button>
                      <div className="min-w-0 flex-1">
                        <div className="text-sm truncate">{todo.title}</div>
                        <div className="flex items-center gap-2 mt-0.5">
                          {todo.priority && (
                            <span className="px-1.5 py-0.5 rounded text-xs font-medium" style={priorityBadge(todo.priority)}>{todo.priority}</span>
                          )}
                          {todo.due_date && (
                            <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Due {formatTime(todo.due_date)}</span>
                          )}
                          {todo.description && (
                            <span className="text-xs truncate" style={{ color: 'var(--color-text-secondary)' }}>{todo.description}</span>
                          )}
                        </div>
                      </div>
                      <button onClick={() => deleteTodo(todo.id)}
                        className="w-6 h-6 rounded flex items-center justify-center cursor-pointer shrink-0 opacity-0 group-hover:opacity-100"
                        style={{ color: 'var(--color-text-secondary)' }}>
                        <Trash2 size={13} />
                      </button>
                    </div>
                  ))}
                </div>
              </div>
            </section>
          )}
        </>
      )}
        </div>
      </div>
      {activeArtifact && (
        <Suspense fallback={null}>
          <ArtifactDrawer artifact={activeArtifact} onClose={() => setActiveArtifact(null)} />
        </Suspense>
      )}
    </div>
  );
}

/* ── Artifact grid card ── */

function ArtifactGridCard({ spec, file, report, onClick }: {
  spec: ArtifactSpec;
  file: ForYouFile | null;
  report: ForYouReport | null;
  onClick: () => void;
}) {
  const isFile = spec.kind === 'file';

  const icon = (() => {
    const color = 'var(--color-text-secondary)';
    if (isFile) {
      const ct = file?.content_type ?? '';
      if (/html/i.test(ct)) return <Globe size={15} style={{ color: '#16a34a' }} />;
      if (/svg|image/i.test(ct)) return <ImageIcon size={15} style={{ color: '#16a34a' }} />;
      return <Files size={15} style={{ color }} />;
    }
    return <FileText size={15} style={{ color: '#6366f1' }} />;
  })();

  const typeLabel = (() => {
    if (isFile) {
      const ct = (file?.content_type ?? '').split('/').pop() ?? 'file';
      return ct;
    }
    return report?.type ?? 'report';
  })();

  const time = isFile ? file?.created_at : (report?.updated_at || report?.created_at);
  const displayTime = formatTimeStatic(time);

  return (
    <button onClick={onClick}
      className="rounded-lg border p-3 text-left cursor-pointer transition-colors hover:bg-[var(--color-bg-secondary)] min-w-0"
      style={{ borderColor: 'var(--color-border)' }}>
      <div className="flex items-start gap-2.5">
        <div className="w-7 h-7 rounded flex items-center justify-center shrink-0 mt-0.5"
          style={{ background: 'var(--color-bg-tertiary)' }}>
          {icon}
        </div>
        <div className="min-w-0 flex-1">
          <div className="text-sm font-medium truncate" style={{ color: 'var(--color-text)' }}>
            {spec.title}
          </div>
          <div className="flex items-center gap-2 mt-1.5">
            <span className="text-[11px] uppercase tracking-wide font-semibold px-1.5 py-0.5 rounded shrink-0"
              style={{
                background: isFile ? '#16a34a' + '18' : '#6366f1' + '18',
                color: isFile ? '#16a34a' : '#6366f1',
              }}>
              {typeLabel}
            </span>
            <span className="text-xs shrink-0" style={{ color: 'var(--color-text-secondary)' }}>
              {displayTime}
            </span>
          </div>
        </div>
      </div>
    </button>
  );
}

function formatTimeStatic(iso: string | null | undefined): string {
  if (!iso) return '';
  const d = new Date(iso);
  const now = Date.now();
  const diffMins = Math.floor((now - d.getTime()) / 60000);
  if (diffMins < 1) return 'just now';
  if (diffMins < 60) return `${diffMins}m ago`;
  const diffHours = Math.floor(diffMins / 60);
  if (diffHours < 24) return `${diffHours}h ago`;
  const diffDays = Math.floor(diffHours / 24);
  if (diffDays < 7) return `${diffDays}d ago`;
  return d.toLocaleDateString();
}

/* ── Token Usage Section ── */

const RANGES: { key: RangeMode; label: string }[] = [
  { key: 'yesterday', label: 'Yest' },
  { key: '7d', label: '7d' },
  { key: '30d', label: '1m' },
  { key: 'custom', label: 'Custom' },
];

function formatLargeNum(n: number): string {
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)}M`;
  if (n >= 1_000) return `${(n / 1_000).toFixed(1)}K`;
  return String(n);
}

function formatCost(usd: number): string {
  if (usd <= 0) return '$0.00';
  if (usd < 0.01) return '< $0.01';
  return `$${usd.toFixed(2)}`;
}

// yyyy-mm-dd in UTC, matching server token-usage day boundaries
function utcDateStr(daysAgo = 0): string {
  const now = new Date();
  return new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate() - daysAgo))
    .toISOString()
    .slice(0, 10);
}

interface UsageChartPoint {
  bucket: string;
  tokens: number;
  cost: number;
  imageJobs: number;
  imageCount: number;
  imageCost: number;
  imageUnpricedJobs: number;
  videoJobs: number;
  videoSeconds: number;
  videoUnknownDurationJobs: number;
  videoCost: number;
  videoUnpricedJobs: number;
  mediaCost: number;
}

function emptyMediaFields() {
  return {
    imageJobs: 0,
    imageCount: 0,
    imageCost: 0,
    imageUnpricedJobs: 0,
    videoJobs: 0,
    videoSeconds: 0,
    videoUnknownDurationJobs: 0,
    videoCost: 0,
    videoUnpricedJobs: 0,
    mediaCost: 0,
  };
}

function mediaFields(bucket?: ForYouMediaBucket) {
  if (!bucket) return emptyMediaFields();
  return {
    imageJobs: bucket.image_jobs,
    imageCount: bucket.image_count,
    imageCost: bucket.image_cost_usd,
    imageUnpricedJobs: bucket.image_unpriced_jobs,
    videoJobs: bucket.video_jobs,
    videoSeconds: bucket.video_seconds,
    videoUnknownDurationJobs: bucket.video_unknown_duration_jobs,
    videoCost: bucket.video_cost_usd,
    videoUnpricedJobs: bucket.video_unpriced_jobs,
    mediaCost: bucket.total_cost_usd,
  };
}

function TokenUsageSection({ tokenUsage, tokenLoading, tokenError, onRetry, tokenRange, onRangeChange,
  customFrom, customTo, onCustomFromChange, onCustomToChange,
}: {
  tokenUsage: ForYouTokenUsage | null;
  tokenLoading: boolean;
  tokenError: string | null;
  onRetry: () => void;
  tokenRange: RangeMode;
  onRangeChange: (r: RangeMode) => void;
  customFrom: string;
  customTo: string;
  onCustomFromChange: (v: string) => void;
  onCustomToChange: (v: string) => void;
}) {
  if (tokenError && !tokenUsage) {
    return (
      <section className="mb-6">
        <div className="flex items-center justify-between mb-3 gap-3">
          <h2 className="text-base font-semibold flex items-center gap-2">
            <Zap size={16} style={{ color: '#f59e0b' }} />
            Usage &amp; Cost
          </h2>
          <RangeSwitcher value={tokenRange} onChange={onRangeChange}
            customFrom={customFrom} customTo={customTo}
            onCustomFromChange={onCustomFromChange} onCustomToChange={onCustomToChange} />
        </div>
        <div role="alert" className="rounded-lg border px-4 py-3 text-sm flex items-center justify-between gap-3"
          style={{ background: '#fef2f2', borderColor: '#fecaca', color: '#b91c1c' }}>
          <span>{tokenError}</span>
          <button type="button" onClick={onRetry}
            className="inline-flex items-center gap-1.5 px-2 py-1 rounded-md border cursor-pointer"
            style={{ borderColor: '#fecaca', background: '#fff' }}>
            <RefreshCw size={14} /> Retry
          </button>
        </div>
      </section>
    );
  }

  if (!tokenUsage) {
    return (
      <section className="mb-6">
        <div className="flex items-center justify-between mb-3 gap-3">
          <h2 className="text-base font-semibold flex items-center gap-2">
            <Zap size={16} style={{ color: '#f59e0b' }} />
            Usage &amp; Cost
          </h2>
          <RangeSwitcher value={tokenRange} onChange={onRangeChange}
            customFrom={customFrom} customTo={customTo}
            onCustomFromChange={onCustomFromChange} onCustomToChange={onCustomToChange} />
        </div>
        <div className="rounded-lg border p-6 text-center text-sm" style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
          {tokenLoading ? 'Loading usage...' : 'No usage data for this period.'}
        </div>
      </section>
    );
  }

  const media = tokenUsage.media;
  const mediaActive = hasMediaActivity(media);
  const hourly = tokenUsage.hourly ?? [];
  const mediaHourly = mediaActive ? (media?.hourly ?? []) : [];
  const mediaDaily = mediaActive ? (media?.daily ?? []) : [];
  const mediaByHour = new Map(mediaHourly.map(m => [m.bucket, m]));
  const mediaByDay = new Map(mediaDaily.map(m => [m.bucket, m]));

  const hasTokenHourly = hourly.length > 0;
  const isSingleDay = tokenUsage.daily.length === 1;
  const mediaOnlySingleDayHourly = isSingleDay && !hasTokenHourly && mediaHourly.length > 0;
  const mediaOnlyChart = (tokenUsage.total_tokens <= 0 && mediaActive) || mediaOnlySingleDayHourly;
  const isHourly = hasTokenHourly || mediaOnlySingleDayHourly;

  const chartData: UsageChartPoint[] = (() => {
    if (mediaOnlySingleDayHourly) {
      return mediaHourly.map(m => ({
        bucket: `${m.bucket.slice(0, 10)} ${m.bucket.slice(11, 16)} UTC`,
        tokens: 0,
        cost: Math.round(m.total_cost_usd * 10000) / 10000,
        ...mediaFields(m),
      }));
    }
    if (hasTokenHourly) {
      return hourly.map(h => ({
        bucket: `${h.hour.slice(0, 10)} ${h.hour.slice(11, 16)} UTC`,
        tokens: h.input_tokens + h.output_tokens,
        cost: Math.round(h.cost_usd * 10000) / 10000,
        ...mediaFields(mediaByHour.get(h.hour)),
      }));
    }
    if (tokenUsage.daily.length > 1) {
      return tokenUsage.daily.map(d => ({
        bucket: `${d.date} UTC`,
        tokens: d.input_tokens + d.output_tokens,
        cost: Math.round(d.cost_usd * 10000) / 10000,
        ...mediaFields(mediaByDay.get(d.date)),
      }));
    }
    return [];
  })();

  const hasTokenActivity = chartData.some(d => d.tokens > 0);
  const hasCostActivity = chartData.some(d => d.cost > 0);
  const hasMediaCostActivity = chartData.some(d => d.mediaCost > 0);
  const hasMediaJobsActivity = chartData.some(d => d.imageJobs > 0 || d.videoJobs > 0);
  const chartCaption = (() => {
    if (mediaOnlySingleDayHourly) return `${mediaHourly[0].bucket.slice(0, 10)} · Images & Videos Hourly (UTC)`;
    if (hasTokenHourly) return `${hourly[0].hour.slice(0, 10)} · Hourly (UTC)`;
    if (tokenUsage.daily.length > 1) {
      return `${tokenUsage.daily[0].date} – ${tokenUsage.daily[tokenUsage.daily.length - 1].date} · UTC`;
    }
    return '';
  })();

  return (
    <section className="mb-6" aria-busy={tokenLoading}>
      {/* Header row */}
      <div className="flex items-center justify-between mb-3 gap-3">
        <h2 className="text-base font-semibold flex items-center gap-2">
          <Zap size={16} style={{ color: '#f59e0b' }} />
          Usage &amp; Cost
        </h2>
        <RangeSwitcher value={tokenRange} onChange={onRangeChange}
          customFrom={customFrom} customTo={customTo}
          onCustomFromChange={onCustomFromChange} onCustomToChange={onCustomToChange} />
      </div>

      {/* Stat cards row */}
      <div className="grid grid-cols-4 gap-3 mb-4">
        <StatCard label="Tokens" value={formatLargeNum(tokenUsage.total_tokens)} color="#6366f1" />
        <StatCard label="Input" value={formatLargeNum(tokenUsage.total_input_tokens)} color="#3b82f6" />
        <StatCard label="Output" value={formatLargeNum(tokenUsage.total_output_tokens)} color="#8b5cf6" />
        <StatCard label="Cost" value={formatCost(tokenUsage.total_cost_usd)} color="#f59e0b" />
      </div>

      <MediaUsageStrip media={media} />

      {/* Chart */}
      {chartData.length > 0 && (
        <div className="rounded-lg border p-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <div className="flex items-center justify-between gap-3 mb-3 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
            <div className="flex items-center gap-4">
              {mediaOnlyChart ? (
                <>
                  {(media?.image_jobs ?? 0) > 0 && (
                    <span className="inline-flex items-center gap-1.5">
                      <span className="w-2.5 h-2.5 rounded-sm" style={{ background: '#0d9488' }} />
                      Image jobs
                    </span>
                  )}
                  {(media?.video_jobs ?? 0) > 0 && (
                    <span className="inline-flex items-center gap-1.5">
                      <span className="w-2.5 h-2.5 rounded-sm" style={{ background: '#e11d48' }} />
                      Video jobs
                    </span>
                  )}
                  {hasMediaCostActivity && (
                    <span className="inline-flex items-center gap-1.5">
                      <span className="w-3 h-0.5 rounded-full" style={{ background: '#f59e0b' }} />
                      Media Cost
                    </span>
                  )}
                </>
              ) : (
                <>
                  <span className="inline-flex items-center gap-1.5">
                    <span className="w-2.5 h-2.5 rounded-sm" style={{ background: '#6366f1' }} />
                    Tokens
                  </span>
                  <span className="inline-flex items-center gap-1.5">
                    <span className="w-3 h-0.5 rounded-full" style={{ background: '#f59e0b' }} />
                    Cost
                  </span>
                </>
              )}
            </div>
            {chartCaption && <span className="tabular-nums">{chartCaption}</span>}
          </div>
          <ResponsiveContainer width="100%" height={200}>
            <ComposedChart data={chartData} margin={{ top: 6, right: 6, left: 0, bottom: 0 }}>
              <defs>
                <linearGradient id="forYouTokensGrad" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="0%" stopColor="#818cf8" stopOpacity={0.85} />
                  <stop offset="100%" stopColor="#6366f1" stopOpacity={0.25} />
                </linearGradient>
              </defs>
              <CartesianGrid vertical={false} strokeDasharray="3 3" stroke="var(--color-border)" strokeOpacity={0.6} />
              <XAxis
                dataKey="bucket"
                axisLine={false}
                tickLine={false}
                tick={{ fontSize: 11, fill: 'var(--color-text-secondary)' }}
                tickFormatter={(value: string) => (isHourly ? value.slice(11, 16) : value.slice(5, 10))}
                minTickGap={isHourly ? 24 : 16}
                interval="preserveStartEnd"
              />
              {mediaOnlyChart ? (
                <>
                  <YAxis
                    yAxisId="jobs"
                    orientation="left"
                    axisLine={false}
                    tickLine={false}
                    tick={{ fontSize: 11, fill: '#0d9488' }}
                    domain={hasMediaJobsActivity ? [0, 'auto'] : [0, 4]}
                    allowDecimals={false}
                    width={48}
                  />
                  {hasMediaCostActivity && (
                    <YAxis
                      yAxisId="cost"
                      orientation="right"
                      axisLine={false}
                      tickLine={false}
                      tick={{ fontSize: 11, fill: '#f59e0b' }}
                      tickFormatter={(v: number) => `$${v.toFixed(2)}`}
                      domain={[0, 'auto']}
                      width={48}
                    />
                  )}
                  <Tooltip
                    cursor={{ fill: 'var(--color-bg-tertiary)', fillOpacity: 0.45 }}
                    content={<UsageTooltip mediaOnly />}
                  />
                  {(media?.image_jobs ?? 0) > 0 && (
                    <Bar
                      yAxisId="jobs"
                      stackId="mediaJobs"
                      dataKey="imageJobs"
                      name="Image jobs"
                      fill="#0d9488"
                      fillOpacity={0.8}
                      radius={(media?.video_jobs ?? 0) > 0 ? [0, 0, 0, 0] : [4, 4, 0, 0]}
                      maxBarSize={isHourly ? 18 : 28}
                    />
                  )}
                  {(media?.video_jobs ?? 0) > 0 && (
                    <Bar
                      yAxisId="jobs"
                      stackId="mediaJobs"
                      dataKey="videoJobs"
                      name="Video jobs"
                      fill="#e11d48"
                      fillOpacity={0.8}
                      radius={[4, 4, 0, 0]}
                      maxBarSize={isHourly ? 18 : 28}
                    />
                  )}
                  {hasMediaCostActivity && (
                    <Line
                      yAxisId="cost"
                      type="monotone"
                      dataKey="mediaCost"
                      name="Media Cost"
                      stroke="#f59e0b"
                      strokeWidth={2}
                      dot={false}
                      activeDot={{ r: 4, fill: '#f59e0b', stroke: 'var(--color-bg-secondary)', strokeWidth: 2 }}
                    />
                  )}
                </>
              ) : (
                <>
                  <YAxis
                    yAxisId="tokens"
                    orientation="left"
                    axisLine={false}
                    tickLine={false}
                    tick={{ fontSize: 11, fill: '#818cf8' }}
                    tickFormatter={formatLargeNum}
                    domain={hasTokenActivity ? [0, 'auto'] : [0, 4]}
                    allowDecimals={false}
                    width={48}
                  />
                  <YAxis
                    yAxisId="cost"
                    orientation="right"
                    axisLine={false}
                    tickLine={false}
                    tick={{ fontSize: 11, fill: '#f59e0b' }}
                    tickFormatter={(v: number) => `$${v.toFixed(2)}`}
                    domain={hasCostActivity ? [0, 'auto'] : [0, 1]}
                    width={48}
                  />
                  <Tooltip
                    cursor={{ fill: 'var(--color-bg-tertiary)', fillOpacity: 0.45 }}
                    content={<UsageTooltip />}
                  />
                  <Bar
                    yAxisId="tokens"
                    dataKey="tokens"
                    name="Tokens"
                    fill="url(#forYouTokensGrad)"
                    radius={[4, 4, 0, 0]}
                    maxBarSize={isHourly ? 18 : 28}
                  />
                  <Line
                    yAxisId="cost"
                    type="monotone"
                    dataKey="cost"
                    name="Cost"
                    stroke="#f59e0b"
                    strokeWidth={2}
                    dot={false}
                    activeDot={{ r: 4, fill: '#f59e0b', stroke: 'var(--color-bg-secondary)', strokeWidth: 2 }}
                  />
                </>
              )}
            </ComposedChart>
          </ResponsiveContainer>
        </div>
      )}
    </section>
  );
}

function UsageTooltip({ active, payload, label, mediaOnly = false }: {
  active?: boolean;
  payload?: Array<{ payload?: UsageChartPoint }>;
  label?: string;
  mediaOnly?: boolean;
}) {
  const point = payload?.[0]?.payload;
  if (!active || !point) return null;

  return (
    <div
      role="status"
      className="rounded-lg border px-3 py-2 text-xs shadow-sm"
      style={{
        background: 'var(--color-bg-secondary)',
        borderColor: 'var(--color-border)',
        color: 'var(--color-text)',
      }}
    >
      <div className="font-medium mb-1.5" style={{ color: 'var(--color-text)' }}>
        {label ?? point.bucket}
      </div>
      <div className="flex flex-col gap-1">
        {!mediaOnly && (
          <>
            <div className="flex items-center justify-between gap-4">
              <span style={{ color: '#6366f1' }}>Tokens</span>
              <span className="font-medium tabular-nums">{formatLargeNum(point.tokens)}</span>
            </div>
            <div className="flex items-center justify-between gap-4">
              <span style={{ color: '#f59e0b' }}>Cost</span>
              <span className="font-medium tabular-nums">${point.cost.toFixed(4)}</span>
            </div>
          </>
        )}
        {point.imageJobs > 0 && (
          <div className="flex items-center justify-between gap-4">
            <span style={{ color: '#0d9488' }}>Images</span>
            <span className="font-medium tabular-nums">
              {formatImageUsage(point.imageJobs, point.imageCount)} · {formatMediaCost(point.imageCost, point.imageJobs, point.imageUnpricedJobs)}
            </span>
          </div>
        )}
        {point.videoJobs > 0 && (
          <div className="flex items-center justify-between gap-4">
            <span style={{ color: '#e11d48' }}>Videos</span>
            <span className="font-medium tabular-nums">
              {formatVideoUsage(point.videoJobs, point.videoSeconds, point.videoUnknownDurationJobs)} · {formatMediaCost(point.videoCost, point.videoJobs, point.videoUnpricedJobs)}
            </span>
          </div>
        )}
        {mediaOnly && point.imageJobs === 0 && point.videoJobs === 0 && (
          <div style={{ color: 'var(--color-text-secondary)' }}>No image or video jobs</div>
        )}
      </div>
    </div>
  );
}

function StatCard({ label, value, color }: { label: string; value: string; color: string }) {
  return (
    <div className="rounded-lg border px-4 py-2.5" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
      <div className="text-xs mb-0.5" style={{ color: 'var(--color-text-secondary)' }}>{label}</div>
      <div className="text-lg font-bold" style={{ color }}>{value}</div>
    </div>
  );
}

function RangeSwitcher({ value, onChange, customFrom, customTo, onCustomFromChange, onCustomToChange }: {
  value: RangeMode;
  onChange: (r: RangeMode) => void;
  customFrom: string;
  customTo: string;
  onCustomFromChange: (v: string) => void;
  onCustomToChange: (v: string) => void;
}) {
  // clicking the field doesn't open the native picker in every browser/window state;
  // force it inside the click gesture so the calendar always pops up
  const openPicker = (e: MouseEvent<HTMLInputElement>) => {
    try {
      e.currentTarget.showPicker?.();
    } catch {
      // already open or showPicker unsupported — native behavior still applies
    }
  };

  return (
    <div className="flex items-center gap-2">
      <div className="flex rounded-lg border overflow-hidden" style={{ borderColor: 'var(--color-border)' }}>
        {RANGES.map(r => (
          <button key={r.key}
            onClick={() => onChange(r.key)}
            className="px-3 py-1.5 text-xs font-medium cursor-pointer transition-colors"
            style={{
              background: value === r.key ? 'var(--color-primary)' : 'transparent',
              color: value === r.key ? '#fff' : 'var(--color-text-secondary)',
            }}>
            {r.label}
          </button>
        ))}
      </div>
      {value === 'custom' && (
        <div className="flex items-center gap-1.5">
          <Calendar size={14} style={{ color: 'var(--color-text-secondary)' }} />
          <input type="date" value={customFrom} onChange={e => onCustomFromChange(e.target.value)}
            onClick={openPicker}
            max={customTo || utcDateStr(0)}
            className="px-2 py-1.5 rounded border text-xs w-32"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }} />
          <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>to</span>
          <input type="date" value={customTo} onChange={e => onCustomToChange(e.target.value)}
            onClick={openPicker}
            min={customFrom} max={utcDateStr(0)}
            className="px-2 py-1.5 rounded border text-xs w-32"
            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }} />
        </div>
      )}
    </div>
  );
}

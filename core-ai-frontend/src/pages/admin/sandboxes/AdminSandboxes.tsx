import { useCallback, useEffect, useState } from 'react';
import {
  AlertOctagon,
  AlertTriangle,
  Box,
  Camera,
  Clock,
  RefreshCw,
  Search,
  Trash2,
} from 'lucide-react';
import { Link, useSearchParams } from 'react-router-dom';
import {
  api,
  type AdminSandboxEvent,
  type AdminSandboxItem,
  type AdminSandboxOverview,
  type AdminSandboxPruneResult,
} from '../../../api/client';
import SandboxDetailDrawer from './SandboxDetailDrawer';
import {
  FAILURE_CODE_OPTIONS,
  badgeStyle,
  formatBytes,
  formatRemainingTtl,
  formatTime,
  getFailureMeta,
} from './sandboxFormatting';

type PageTab = 'instances' | 'events';
type QuickFilter = 'all' | 'abnormal' | 'oom' | 'orphan';

const EVENTS_PAGE_SIZE = 50;
const OOM_CODES = 'CONTAINER_OOM_KILLED,SUBPROCESS_OOM_KILLED';
const K8S_SCHED_IMAGE_CODES = 'POD_EVICTED,POD_UNSCHEDULABLE,IMAGE_PULL_ERROR';
const SNAPSHOT_CODES = 'SNAPSHOT_CAPTURE_FAILED,SNAPSHOT_RESTORE_DEGRADED';

export default function AdminSandboxes() {
  const [searchParams, setSearchParams] = useSearchParams();
  const [tab, setTab] = useState<PageTab>('instances');
  const [overview, setOverview] = useState<AdminSandboxOverview | null>(null);
  const [items, setItems] = useState<AdminSandboxItem[]>([]);
  const [events, setEvents] = useState<AdminSandboxEvent[]>([]);
  const [eventsTotal, setEventsTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [banner, setBanner] = useState('');

  const [search, setSearch] = useState('');
  const [kindFilter, setKindFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState('');
  const [quickFilter, setQuickFilter] = useState<QuickFilter>('all');

  const [eventHours, setEventHours] = useState(24);
  const [eventOnlyFailures, setEventOnlyFailures] = useState(true);
  const [eventFailureCode, setEventFailureCode] = useState('');
  const [eventTypeFilter, setEventTypeFilter] = useState('');
  const [eventSearch, setEventSearch] = useState('');
  const [eventOffset, setEventOffset] = useState(0);
  const [expandedEventId, setExpandedEventId] = useState<string | null>(null);

  const [selectedSandboxId, setSelectedSandboxId] = useState<string | null>(searchParams.get('sandboxId'));
  const [prunePreview, setPrunePreview] = useState<AdminSandboxPruneResult | null>(null);
  const [pruning, setPruning] = useState(false);

  const loadOverviewAndInstances = useCallback(async () => {
    setLoading(true);
    setError('');
    try {
      const [ov, list] = await Promise.all([
        api.adminSandboxes.overview(),
        api.adminSandboxes.list({
          q: search || undefined,
          kind: kindFilter || undefined,
          status: statusFilter || undefined,
          onlyAbnormal: quickFilter === 'abnormal' || undefined,
          onlyOom: quickFilter === 'oom' || undefined,
          onlyOrphan: quickFilter === 'orphan' || undefined,
        }),
      ]);
      setOverview(ov);
      setItems(list.items ?? []);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to load sandboxes');
    } finally {
      setLoading(false);
    }
  }, [search, kindFilter, statusFilter, quickFilter]);

  const loadEvents = useCallback(async () => {
    setLoading(true);
    setError('');
    try {
      const res = await api.adminSandboxes.events({
        q: eventSearch.trim() || undefined,
        hours: eventHours,
        onlyFailures: eventOnlyFailures || undefined,
        failureCode: eventFailureCode || undefined,
        eventType: eventTypeFilter || undefined,
        limit: EVENTS_PAGE_SIZE,
        offset: eventOffset,
      });
      setEvents(res.items ?? []);
      setEventsTotal(res.total ?? 0);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to load sandbox events');
    } finally {
      setLoading(false);
    }
  }, [eventHours, eventOnlyFailures, eventFailureCode, eventTypeFilter, eventSearch, eventOffset]);

  useEffect(() => {
    if (tab === 'instances') {
      void loadOverviewAndInstances();
    } else {
      void loadEvents();
    }
  }, [tab, loadOverviewAndInstances, loadEvents]);

  function openSandbox(id: string) {
    setSelectedSandboxId(id);
    setSearchParams(prev => {
      const next = new URLSearchParams(prev);
      next.set('sandboxId', id);
      return next;
    });
  }

  function closeSandbox() {
    setSelectedSandboxId(null);
    setSearchParams(prev => {
      const next = new URLSearchParams(prev);
      next.delete('sandboxId');
      return next;
    });
  }

  function jumpToEvents(opts: { failureCode?: string; eventType?: string }) {
    setEventFailureCode(opts.failureCode ?? '');
    setEventTypeFilter(opts.eventType ?? '');
    setEventOnlyFailures(true);
    setEventHours(24);
    setEventOffset(0);
    setTab('events');
  }

  async function handlePreviewPrune() {
    setError('');
    try {
      const preview = await api.adminSandboxes.pruneOrphans(true);
      setPrunePreview(preview);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to preview orphan cleanup');
    }
  }

  async function handleConfirmPrune() {
    setPruning(true);
    setError('');
    try {
      const res = await api.adminSandboxes.pruneOrphans(false);
      setPrunePreview(null);
      setBanner(`Pruned ${res.deletedCount ?? 0} orphan resource(s) / dangling binding(s).`);
      await loadOverviewAndInstances();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to prune orphans');
    } finally {
      setPruning(false);
    }
  }

  const liveTotal = (overview?.claimsLive ?? 0) + (overview?.directCrsLive ?? 0) + (overview?.podsLive ?? 0);
  const orphanTotal = (overview?.orphansTotal ?? 0) + (overview?.danglingBindingsTotal ?? 0);

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between gap-3 flex-wrap">
        <div>
          <div className="flex items-center gap-2">
            <Box size={20} />
            <h1 className="text-xl font-semibold">Sandboxes</h1>
            {overview?.providerType && (
              <span className="text-xs px-2 py-0.5 rounded-full font-mono" style={badgeStyle(overview.enabled ? 'ok' : 'neutral')}>
                {overview.providerType}
              </span>
            )}
          </div>
          <p className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            Cluster-wide sandbox reconciliation, OOM &amp; Kubernetes failure diagnostics, snapshots, and lifecycle audit.
          </p>
        </div>

        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => void handlePreviewPrune()}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium"
            style={orphanTotal > 0 ? badgeStyle('warn') : { background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border)' }}
          >
            <Trash2 size={13} /> Prune Orphans {orphanTotal > 0 ? `(${orphanTotal})` : ''}
          </button>
          <button
            type="button"
            onClick={() => void (tab === 'instances' ? loadOverviewAndInstances() : loadEvents())}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium"
            style={{ background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border)' }}
          >
            <RefreshCw size={13} className={loading ? 'animate-spin' : ''} /> Refresh
          </button>
        </div>
      </div>

      {error && (
        <div className="text-sm px-3.5 py-2.5 rounded-lg" style={badgeStyle('danger')}>
          {error}
          {eventsTotal > EVENTS_PAGE_SIZE && (
            <div className="flex items-center justify-between text-xs pt-2">
              <span style={{ color: 'var(--color-text-secondary)' }}>
                Showing {eventOffset + 1}–{Math.min(eventOffset + events.length, eventsTotal)} of {eventsTotal}
              </span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={eventOffset === 0}
                  onClick={() => setEventOffset(Math.max(0, eventOffset - EVENTS_PAGE_SIZE))}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset === 0 ? 0.5 : 1 }}
                >
                  Previous
                </button>
                <button
                  type="button"
                  disabled={eventOffset + EVENTS_PAGE_SIZE >= eventsTotal}
                  onClick={() => setEventOffset(eventOffset + EVENTS_PAGE_SIZE)}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset + EVENTS_PAGE_SIZE >= eventsTotal ? 0.5 : 1 }}
                >
                  Next
                </button>
              </div>
            </div>
          )}
        </div>
      )}
      {banner && (
        <div className="text-sm px-3.5 py-2.5 rounded-lg flex items-center justify-between" style={badgeStyle('ok')}>
          <span>{banner}</span>
          <button type="button" onClick={() => setBanner('')} className="text-xs underline">Dismiss</button>
          {eventsTotal > EVENTS_PAGE_SIZE && (
            <div className="flex items-center justify-between text-xs pt-2">
              <span style={{ color: 'var(--color-text-secondary)' }}>
                Showing {eventOffset + 1}–{Math.min(eventOffset + events.length, eventsTotal)} of {eventsTotal}
              </span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={eventOffset === 0}
                  onClick={() => setEventOffset(Math.max(0, eventOffset - EVENTS_PAGE_SIZE))}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset === 0 ? 0.5 : 1 }}
                >
                  Previous
                </button>
                <button
                  type="button"
                  disabled={eventOffset + EVENTS_PAGE_SIZE >= eventsTotal}
                  onClick={() => setEventOffset(eventOffset + EVENTS_PAGE_SIZE)}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset + EVENTS_PAGE_SIZE >= eventsTotal ? 0.5 : 1 }}
                >
                  Next
                </button>
              </div>
            </div>
          )}
        </div>
      )}

      {overview && (
        <div className="space-y-3">
          <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
            <div className="p-4 rounded-xl" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
              <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Live Sandboxes</div>
              <div className="text-2xl font-semibold mt-1">{liveTotal}</div>
              <div className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Claims: {overview.claimsLive ?? 0} · Direct: {overview.directCrsLive ?? 0}
                {(overview.podsLive ?? 0) > 0 && ` · Pods: ${overview.podsLive}`}
              </div>
            </div>
            <div className="p-4 rounded-xl" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
              <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Warm Pool</div>
              <div className="text-2xl font-semibold mt-1">
                {overview.warmPoolReady ?? 0} / {overview.warmPoolDesired ?? 0}
              </div>
              <div className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Creates: {overview.createsTotal ?? 0} (Failed: {overview.createsFailedTotal ?? 0})
              </div>
            </div>
            <div className="p-4 rounded-xl" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
              <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Active Bindings</div>
              <div className="text-2xl font-semibold mt-1">{overview.bindingsTotal ?? 0}</div>
              <div className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Evicted: {overview.evictedTotal ?? 0} · Rejected: {overview.rejectedTotal ?? 0}
              </div>
            </div>
            <button
              type="button"
              onClick={() => {
                setQuickFilter('orphan');
                setTab('instances');
              }}
              className="p-4 rounded-xl text-left transition"
              style={{
                background: 'var(--color-bg-secondary)',
                border: orphanTotal > 0 ? '1px solid rgba(217, 119, 6, 0.5)' : '1px solid var(--color-border)',
              }}
            >
              <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Orphans &amp; Dangling</div>
              <div className="text-2xl font-semibold mt-1" style={orphanTotal > 0 ? { color: '#d97706' } : undefined}>
                {orphanTotal}
              </div>
              <div className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Orphan CRs: {overview.orphansTotal ?? 0} · Dangling: {overview.danglingBindingsTotal ?? 0}
              </div>
            </button>
          </div>

          <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
            <button
              type="button"
              onClick={() => jumpToEvents({ failureCode: OOM_CODES })}
              className="p-3.5 rounded-xl text-left flex items-center justify-between"
              style={{
                background: 'var(--color-bg-secondary)',
                border: (overview.oomCount24h ?? 0) > 0 ? '1px solid rgba(220, 38, 38, 0.5)' : '1px solid var(--color-border)',
              }}
            >
              <div>
                <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>OOM Kills (24h)</div>
                <div className="text-xl font-semibold mt-0.5" style={(overview.oomCount24h ?? 0) > 0 ? { color: '#dc2626' } : undefined}>
                  {overview.oomCount24h ?? 0}
                </div>
              </div>
              <AlertOctagon size={18} style={{ color: (overview.oomCount24h ?? 0) > 0 ? '#dc2626' : 'var(--color-text-secondary)' }} />
            </button>

            <button
              type="button"
              onClick={() => jumpToEvents({ eventType: 'REPLACED' })}
              className="p-3.5 rounded-xl text-left flex items-center justify-between"
              style={{
                background: 'var(--color-bg-secondary)',
                border: (overview.replacedCount24h ?? 0) > 0 ? '1px solid rgba(217, 119, 6, 0.5)' : '1px solid var(--color-border)',
              }}
            >
              <div>
                <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Replaced (24h)</div>
                <div className="text-xl font-semibold mt-0.5" style={(overview.replacedCount24h ?? 0) > 0 ? { color: '#d97706' } : undefined}>
                  {overview.replacedCount24h ?? 0}
                </div>
              </div>
              <AlertTriangle size={18} style={{ color: (overview.replacedCount24h ?? 0) > 0 ? '#d97706' : 'var(--color-text-secondary)' }} />
            </button>

            <button
              type="button"
              onClick={() => jumpToEvents({ failureCode: K8S_SCHED_IMAGE_CODES })}
              className="p-3.5 rounded-xl text-left flex items-center justify-between"
              style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}
            >
              <div>
                <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Evicted / Sched / Image (24h)</div>
                <div className="text-xl font-semibold mt-0.5">{overview.evictedOrScheduledFailed24h ?? 0}</div>
              </div>
              <AlertTriangle size={18} style={{ color: 'var(--color-text-secondary)' }} />
            </button>

            <button
              type="button"
              onClick={() => jumpToEvents({ failureCode: SNAPSHOT_CODES })}
              className="p-3.5 rounded-xl text-left flex items-center justify-between"
              style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}
            >
              <div>
                <div className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>Snapshot Failures (24h)</div>
                <div className="text-xl font-semibold mt-0.5">{overview.snapshotFailed24h ?? 0}</div>
              </div>
              <Camera size={18} style={{ color: 'var(--color-text-secondary)' }} />
            </button>
          </div>
          {eventsTotal > EVENTS_PAGE_SIZE && (
            <div className="flex items-center justify-between text-xs pt-2">
              <span style={{ color: 'var(--color-text-secondary)' }}>
                Showing {eventOffset + 1}–{Math.min(eventOffset + events.length, eventsTotal)} of {eventsTotal}
              </span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={eventOffset === 0}
                  onClick={() => setEventOffset(Math.max(0, eventOffset - EVENTS_PAGE_SIZE))}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset === 0 ? 0.5 : 1 }}
                >
                  Previous
                </button>
                <button
                  type="button"
                  disabled={eventOffset + EVENTS_PAGE_SIZE >= eventsTotal}
                  onClick={() => setEventOffset(eventOffset + EVENTS_PAGE_SIZE)}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset + EVENTS_PAGE_SIZE >= eventsTotal ? 0.5 : 1 }}
                >
                  Next
                </button>
              </div>
            </div>
          )}
        </div>
      )}

      <div className="flex items-center gap-2 border-b pb-2" style={{ borderColor: 'var(--color-border)' }}>
        <button
          type="button"
          onClick={() => setTab('instances')}
          className="px-3.5 py-1.5 rounded-lg text-sm font-medium"
          style={tab === 'instances' ? badgeStyle('info') : { color: 'var(--color-text-secondary)' }}
        >
          Live Instances ({items.length})
        </button>
        <button
          type="button"
          onClick={() => setTab('events')}
          className="px-3.5 py-1.5 rounded-lg text-sm font-medium"
          style={tab === 'events' ? badgeStyle('info') : { color: 'var(--color-text-secondary)' }}
        >
          Events &amp; Incidents {tab === 'events' ? `(${eventsTotal})` : ''}
        </button>
      </div>

      {tab === 'instances' && (
        <div className="space-y-4">
          <div className="flex items-center gap-2 flex-wrap">
            <div className="relative flex-1 min-w-[220px] max-w-sm">
              <Search size={14} className="absolute left-3 top-1/2 -translate-y-1/2" style={{ color: 'var(--color-text-secondary)' }} />
              <input
                type="text"
                value={search}
                onChange={e => setSearch(e.target.value)}
                placeholder="Search sandbox ID, session, user, failure…"
                className="w-full pl-8 pr-3 py-1.5 rounded-lg text-xs"
                style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}
              />
            </div>

            <select
              value={kindFilter}
              onChange={e => setKindFilter(e.target.value)}
              className="px-2.5 py-1.5 rounded-lg text-xs"
              style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}
              aria-label="Filter by kind"
            >
              <option value="">All Kinds</option>
              <option value="claim">Claim (WarmPool)</option>
              <option value="direct">Direct CR</option>
              <option value="workspace">Workspace</option>
              <option value="pod">K8s Pod</option>
              <option value="local">Local / Docker</option>
            </select>

            <select
              value={statusFilter}
              onChange={e => setStatusFilter(e.target.value)}
              className="px-2.5 py-1.5 rounded-lg text-xs"
              style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}
              aria-label="Filter by status"
            >
              <option value="">All Status</option>
              <option value="READY">READY</option>
              <option value="CREATING">CREATING</option>
              <option value="ERROR">ERROR</option>
              <option value="TERMINATED">TERMINATED</option>
            </select>

            <div className="flex items-center gap-1">
              {(['all', 'abnormal', 'oom', 'orphan'] as QuickFilter[]).map(qf => (
                <button
                  key={qf}
                  type="button"
                  onClick={() => setQuickFilter(qf)}
                  className="px-2.5 py-1.5 rounded-lg text-xs font-medium capitalize"
                  style={quickFilter === qf ? badgeStyle(qf === 'oom' ? 'danger' : qf === 'all' ? 'info' : 'warn') : badgeStyle('neutral')}
                >
                  {qf === 'oom' ? 'OOM Only' : qf === 'abnormal' ? 'Abnormal' : qf === 'orphan' ? 'Orphans' : 'All'}
                </button>
              ))}
            </div>
          </div>

          <div className="rounded-xl overflow-x-auto" style={{ border: '1px solid var(--color-border)', background: 'var(--color-bg-secondary)' }}>
            <table className="w-full text-left text-xs">
              <thead>
                <tr className="border-b" style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
                  <th className="py-2.5 px-3 font-medium">Sandbox</th>
                  <th className="py-2.5 px-3 font-medium">Status &amp; Diagnosis</th>
                  <th className="py-2.5 px-3 font-medium">Owner / Session</th>
                  <th className="py-2.5 px-3 font-medium">Memory / OOM</th>
                  <th className="py-2.5 px-3 font-medium">TTL &amp; Snapshot</th>
                  <th className="py-2.5 px-3 font-medium text-right">Actions</th>
                </tr>
              </thead>
              <tbody>
                {items.length === 0 ? (
                  <tr>
                    <td colSpan={6} className="py-8 text-center" style={{ color: 'var(--color-text-secondary)' }}>
                      {loading ? 'Loading sandboxes…' : 'No sandboxes match the current filters.'}
                    </td>
                  </tr>
                ) : (
                  items.map(item => {
                    const fm = getFailureMeta(item.failureCode);
                    const ttl = formatRemainingTtl(item.shutdownTime);
                    const memPct =
                      item.memoryUsageBytes != null && item.memoryLimitBytes != null && item.memoryLimitBytes > 0
                        ? Math.min(100, Math.round((item.memoryUsageBytes / item.memoryLimitBytes) * 100))
                        : null;
                    return (
                      <tr
                        key={item.sandboxId}
                        onClick={() => openSandbox(item.sandboxId)}
                        className="border-b cursor-pointer hover:opacity-90"
                        style={{ borderColor: 'var(--color-border)' }}
                      >
                        <td className="py-2.5 px-3 align-top">
                          <div className="font-mono font-medium">{item.sandboxId}</div>
                          <div className="flex items-center gap-1.5 mt-1 flex-wrap">
                            <span className="px-1.5 py-0.5 rounded" style={badgeStyle('neutral')}>{item.kind || '-'}</span>
                            {item.reconciliationState && item.reconciliationState !== 'BOUND' && (
                              <span
                                className="px-1.5 py-0.5 rounded"
                                style={badgeStyle(item.reconciliationState === 'WORKSPACE' ? 'info' : 'warn')}
                              >
                                {item.reconciliationState}
                              </span>
                            )}
                            {item.turnActive && (
                              <span className="px-1.5 py-0.5 rounded" style={badgeStyle('info')}>Active Turn</span>
                            )}
                          </div>
                        </td>
                        <td className="py-2.5 px-3 align-top max-w-xs">
                          <div className="flex items-center gap-1.5 flex-wrap">
                            <span
                              className="px-1.5 py-0.5 rounded font-medium"
                              style={badgeStyle(item.status === 'READY' ? 'ok' : item.status === 'ERROR' ? 'danger' : 'neutral')}
                            >
                              {item.status || '-'}
                            </span>
                            {fm && (
                              <span className="px-1.5 py-0.5 rounded font-medium" style={badgeStyle(fm.tone)}>
                                {fm.label}
                              </span>
                            )}
                            {(item.restartCount ?? 0) > 0 && (
                              <span className="px-1.5 py-0.5 rounded" style={badgeStyle('warn')}>
                                Restart ×{item.restartCount}
                              </span>
                            )}
                          </div>
                          {item.failureSummary && (
                            <div className="mt-1 truncate" style={{ color: '#dc2626' }} title={item.failureSummary}>
                              {item.failureSummary}
                            </div>
                          )}
                        </td>
                        <td className="py-2.5 px-3 align-top">
                          <div className="font-mono truncate max-w-[160px]" title={item.userId || ''}>{item.userId || '-'}</div>
                          {item.sessionId ? (
                            <Link
                              to={`/traces?q=${encodeURIComponent(item.sessionId)}`}
                              onClick={e => e.stopPropagation()}
                              className="font-mono underline text-[11px] block truncate max-w-[160px] mt-0.5"
                              style={{ color: 'var(--color-text-secondary)' }}
                              title={item.sessionId}
                            >
                              {item.sessionId}
                            </Link>
                          ) : (
                            <span style={{ color: 'var(--color-text-secondary)' }}>No session</span>
                          )}
                        </td>
                        <td className="py-2.5 px-3 align-top">
                          <div className="font-mono">
                            {formatBytes(item.memoryUsageBytes)} / {formatBytes(item.memoryLimitBytes)}
                          </div>
                          {memPct != null && (
                            <div className="w-24 h-1.5 rounded-full mt-1 overflow-hidden" style={{ background: 'var(--color-bg-tertiary)' }}>
                              <div
                                className="h-full rounded-full"
                                style={{
                                  width: `${memPct}%`,
                                  background: memPct >= 90 ? '#dc2626' : memPct >= 75 ? '#d97706' : '#2563eb',
                                }}
                              />
                            </div>
                          )}
                          {(item.oomKillCount ?? 0) > 0 && (
                            <div className="text-[11px] mt-0.5 font-medium" style={{ color: '#dc2626' }}>
                              cgroup OOM ×{item.oomKillCount}
                            </div>
                          )}
                        </td>
                        <td className="py-2.5 px-3 align-top">
                          <div style={{ color: ttl.expired ? '#dc2626' : ttl.soon ? '#d97706' : undefined }}>
                            <Clock size={11} className="inline mr-1" />
                            {ttl.text}
                          </div>
                          <div className="text-[11px] mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
                            {item.latestSnapshotAt
                              ? `Snap: ${formatTime(item.latestSnapshotAt)} (${formatBytes(item.latestSnapshotBytes)})`
                              : 'No snapshot'}
                          </div>
                        </td>
                        <td className="py-2.5 px-3 align-top text-right">
                          <button
                            type="button"
                            onClick={e => {
                              e.stopPropagation();
                              openSandbox(item.sandboxId);
                            }}
                            className="px-2.5 py-1 rounded-lg text-xs font-medium"
                            style={{ background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border)' }}
                          >
                            Inspect
                          </button>
                        </td>
                      </tr>
                    );
                  })
                )}
              </tbody>
            </table>
          </div>
          {eventsTotal > EVENTS_PAGE_SIZE && (
            <div className="flex items-center justify-between text-xs pt-2">
              <span style={{ color: 'var(--color-text-secondary)' }}>
                Showing {eventOffset + 1}–{Math.min(eventOffset + events.length, eventsTotal)} of {eventsTotal}
              </span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={eventOffset === 0}
                  onClick={() => setEventOffset(Math.max(0, eventOffset - EVENTS_PAGE_SIZE))}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset === 0 ? 0.5 : 1 }}
                >
                  Previous
                </button>
                <button
                  type="button"
                  disabled={eventOffset + EVENTS_PAGE_SIZE >= eventsTotal}
                  onClick={() => setEventOffset(eventOffset + EVENTS_PAGE_SIZE)}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset + EVENTS_PAGE_SIZE >= eventsTotal ? 0.5 : 1 }}
                >
                  Next
                </button>
              </div>
            </div>
          )}
        </div>
      )}

      {tab === 'events' && (
        <div className="space-y-4">
          <div className="flex items-center gap-2 flex-wrap">
            <input
              type="text"
              value={eventSearch}
              onChange={e => {
                setEventSearch(e.target.value);
                setEventOffset(0);
              }}
              placeholder="Search sandbox, session, user, pod, summary…"
              className="px-3 py-1.5 rounded-lg text-xs min-w-[240px]"
              style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}
            />
            <select
              value={eventHours}
              onChange={e => {
                setEventHours(Number(e.target.value));
                setEventOffset(0);
              }}
              className="px-2.5 py-1.5 rounded-lg text-xs"
              style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}
              aria-label="Event time range"
            >
              <option value={1}>Last 1h</option>
              <option value={6}>Last 6h</option>
              <option value={24}>Last 24h</option>
              <option value={168}>Last 7d</option>
              <option value={720}>Last 30d</option>
            </select>
            <select
              value={eventFailureCode}
              onChange={e => {
                setEventFailureCode(e.target.value);
                setEventOffset(0);
              }}
              className="px-2.5 py-1.5 rounded-lg text-xs"
              style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}
              aria-label="Filter by failure reason"
            >
              <option value="">All Failure Reasons</option>
              <option value={OOM_CODES}>All OOM (Container + Subprocess)</option>
              <option value={K8S_SCHED_IMAGE_CODES}>Evicted / Unschedulable / Image Pull</option>
              <option value={SNAPSHOT_CODES}>All Snapshot Failures</option>
              {FAILURE_CODE_OPTIONS.map(opt => (
                <option key={opt.code} value={opt.code}>{opt.label}</option>
              ))}
            </select>
            <select
              value={eventTypeFilter}
              onChange={e => {
                setEventTypeFilter(e.target.value);
                setEventOffset(0);
              }}
              className="px-2.5 py-1.5 rounded-lg text-xs"
              style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}
              aria-label="Filter by event type"
            >
              <option value="">All Event Types</option>
              <option value="SUBPROCESS_OOM">SUBPROCESS_OOM</option>
              <option value="REPLACED">REPLACED</option>
              <option value="FAILED">FAILED</option>
              <option value="EVICTED">EVICTED</option>
              <option value="EXPIRED">EXPIRED</option>
              <option value="SNAPSHOT_FAILED">SNAPSHOT_FAILED</option>
              <option value="RESTORE_DEGRADED">RESTORE_DEGRADED</option>
              <option value="CREATED">CREATED</option>
              <option value="ADMIN_ACTION">ADMIN_ACTION</option>
            </select>
            <label className="inline-flex items-center gap-1.5 text-xs ml-1">
              <input
                type="checkbox"
                checked={eventOnlyFailures}
                onChange={e => {
                  setEventOnlyFailures(e.target.checked);
                  setEventOffset(0);
                }}
              />
              Failures &amp; warnings only
            </label>
          </div>

          <div className="space-y-2">
            {events.length === 0 ? (
              <div className="p-8 text-center text-xs rounded-xl" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)', color: 'var(--color-text-secondary)' }}>
                {loading ? 'Loading events…' : 'No sandbox events found for the selected filters.'}
              </div>
            ) : (
              events.map(ev => {
                const fm = getFailureMeta(ev.failureCode);
                const expanded = expandedEventId === ev.id;
                return (
                  <div key={ev.id} className="p-3.5 rounded-xl text-xs" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                    <div className="flex items-center justify-between gap-2 flex-wrap">
                      <div className="flex items-center gap-2 flex-wrap">
                        <span className="px-2 py-0.5 rounded font-mono font-medium" style={badgeStyle(ev.severity === 'ERROR' ? 'danger' : ev.severity === 'WARN' ? 'warn' : 'neutral')}>
                          {ev.eventType}
                        </span>
                        {fm && (
                          <span className="px-2 py-0.5 rounded font-medium" style={badgeStyle(fm.tone)}>
                            {fm.label}
                          </span>
                        )}
                        <button
                          type="button"
                          onClick={() => openSandbox(ev.sandboxId)}
                          className="font-mono underline font-medium"
                        >
                          {ev.sandboxId}
                        </button>
                        {ev.exitCode != null && <span className="font-mono">exit={ev.exitCode}</span>}
                        {ev.k8sReason && <span className="font-mono">({ev.k8sReason})</span>}
                      </div>
                      <span style={{ color: 'var(--color-text-secondary)' }}>{formatTime(ev.createdAt)}</span>
                    </div>
                    <div className="mt-1.5 text-sm">{ev.summary}</div>
                    <div className="mt-1.5 flex items-center gap-3 flex-wrap" style={{ color: 'var(--color-text-secondary)' }}>
                      {ev.sessionId && (
                        <Link to={`/traces?q=${encodeURIComponent(ev.sessionId)}`} className="font-mono underline">
                          session: {ev.sessionId}
                        </Link>
                      )}
                      {ev.userId && <span className="font-mono">user: {ev.userId}</span>}
                      {ev.podName && <span className="font-mono">pod: {ev.podName}</span>}
                      {ev.serverPod && <span>server: {ev.serverPod}</span>}
                      {ev.detailJson && (
                        <button type="button" className="underline" onClick={() => setExpandedEventId(expanded ? null : ev.id)}>
                          {expanded ? 'Hide detail JSON' : 'Show detail JSON'}
                        </button>
                      )}
                    </div>
                    {expanded && ev.detailJson && (
                      <pre className="mt-2 p-2.5 rounded overflow-x-auto text-[11px]" style={{ background: 'var(--color-bg-primary)' }}>
                        {ev.detailJson}
                      </pre>
                    )}
                  </div>
                );
              })
            )}
          </div>
          {eventsTotal > EVENTS_PAGE_SIZE && (
            <div className="flex items-center justify-between text-xs pt-2">
              <span style={{ color: 'var(--color-text-secondary)' }}>
                Showing {eventOffset + 1}–{Math.min(eventOffset + events.length, eventsTotal)} of {eventsTotal}
              </span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={eventOffset === 0}
                  onClick={() => setEventOffset(Math.max(0, eventOffset - EVENTS_PAGE_SIZE))}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset === 0 ? 0.5 : 1 }}
                >
                  Previous
                </button>
                <button
                  type="button"
                  disabled={eventOffset + EVENTS_PAGE_SIZE >= eventsTotal}
                  onClick={() => setEventOffset(eventOffset + EVENTS_PAGE_SIZE)}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset + EVENTS_PAGE_SIZE >= eventsTotal ? 0.5 : 1 }}
                >
                  Next
                </button>
              </div>
            </div>
          )}
        </div>
      )}

      {prunePreview && (
        <div className="fixed inset-0 z-50 flex items-center justify-center p-4" style={{ background: 'rgba(0,0,0,0.45)' }}>
          <div className="w-full max-w-lg rounded-xl p-5 space-y-4" style={{ background: 'var(--color-bg-primary)', border: '1px solid var(--color-border)' }}>
            <h3 className="text-base font-semibold">Prune Orphan Sandbox Resources</h3>
            <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              Dry-run preview (only orphan K8s resources older than 5 minutes and dangling DB bindings are included):
            </p>
            <div className="text-xs space-y-2 max-h-64 overflow-y-auto">
              <div>
                <div className="font-semibold mb-1">Orphan K8s Resources ({prunePreview.orphanResources.length})</div>
                {prunePreview.orphanResources.length === 0 ? (
                  <div style={{ color: 'var(--color-text-secondary)' }}>None</div>
                ) : (
                  <ul className="list-disc pl-5 font-mono space-y-0.5">
                    {prunePreview.orphanResources.map(id => <li key={id}>{id}</li>)}
                  </ul>
                )}
              </div>
              <div>
                <div className="font-semibold mb-1">Dangling Session Bindings ({prunePreview.danglingBindingSessions.length})</div>
                {prunePreview.danglingBindingSessions.length === 0 ? (
                  <div style={{ color: 'var(--color-text-secondary)' }}>None</div>
                ) : (
                  <ul className="list-disc pl-5 font-mono space-y-0.5">
                    {prunePreview.danglingBindingSessions.map(sid => <li key={sid}>{sid}</li>)}
                  </ul>
                )}
              </div>
            </div>
            <div className="flex items-center justify-end gap-2">
              <button
                type="button"
                onClick={() => setPrunePreview(null)}
                className="px-3 py-1.5 rounded-lg text-xs"
                style={{ background: 'var(--color-bg-tertiary)' }}
              >
                Close
              </button>
              <button
                type="button"
                disabled={pruning || (prunePreview.orphanResources.length === 0 && prunePreview.danglingBindingSessions.length === 0)}
                onClick={() => void handleConfirmPrune()}
                className="px-3 py-1.5 rounded-lg text-xs font-medium"
                style={{ background: '#dc2626', color: '#fff', opacity: pruning ? 0.6 : 1 }}
              >
                {pruning ? 'Pruning…' : 'Confirm Prune'}
              </button>
            </div>
          </div>
          {eventsTotal > EVENTS_PAGE_SIZE && (
            <div className="flex items-center justify-between text-xs pt-2">
              <span style={{ color: 'var(--color-text-secondary)' }}>
                Showing {eventOffset + 1}–{Math.min(eventOffset + events.length, eventsTotal)} of {eventsTotal}
              </span>
              <div className="flex items-center gap-2">
                <button
                  type="button"
                  disabled={eventOffset === 0}
                  onClick={() => setEventOffset(Math.max(0, eventOffset - EVENTS_PAGE_SIZE))}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset === 0 ? 0.5 : 1 }}
                >
                  Previous
                </button>
                <button
                  type="button"
                  disabled={eventOffset + EVENTS_PAGE_SIZE >= eventsTotal}
                  onClick={() => setEventOffset(eventOffset + EVENTS_PAGE_SIZE)}
                  className="px-2.5 py-1 rounded-lg"
                  style={{ background: 'var(--color-bg-tertiary)', opacity: eventOffset + EVENTS_PAGE_SIZE >= eventsTotal ? 0.5 : 1 }}
                >
                  Next
                </button>
              </div>
            </div>
          )}
        </div>
      )}

      <SandboxDetailDrawer
        sandboxId={selectedSandboxId}
        onClose={closeSandbox}
        onActionDone={msg => {
          setBanner(msg);
          void loadOverviewAndInstances();
        }}
      />
    </div>
  );
}

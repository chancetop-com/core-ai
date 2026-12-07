import { useCallback, useEffect, useState } from 'react';
import {
  AlertTriangle,
  Camera,
  Clock,
  FileText,
  RefreshCw,
  Terminal,
  Trash2,
  X,
} from 'lucide-react';
import { Link } from 'react-router-dom';
import { api, type AdminSandboxDetail, type AdminSandboxLogs } from '../../../api/client';
import {
  badgeStyle,
  formatBytes,
  formatDuration,
  formatRemainingTtl,
  formatTime,
  getFailureMeta,
} from './sandboxFormatting';

interface Props {
  sandboxId: string | null;
  onClose: () => void;
  onActionDone: (message: string) => void;
}

type DrawerTab = 'diagnostics' | 'logs' | 'snapshots';

export default function SandboxDetailDrawer({ sandboxId, onClose, onActionDone }: Props) {
  const [detail, setDetail] = useState<AdminSandboxDetail | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [tab, setTab] = useState<DrawerTab>('diagnostics');
  const [logs, setLogs] = useState<AdminSandboxLogs | null>(null);
  const [logsLoading, setLogsLoading] = useState(false);
  const [previousLogs, setPreviousLogs] = useState(false);
  const [busyAction, setBusyAction] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [snapBeforeDelete, setSnapBeforeDelete] = useState(true);
  const [forceDelete, setForceDelete] = useState(false);
  const [expandedEventId, setExpandedEventId] = useState<string | null>(null);

  const loadDetail = useCallback(async () => {
    if (!sandboxId) return;
    setLoading(true);
    setError('');
    try {
      const data = await api.adminSandboxes.detail(sandboxId);
      setDetail(data);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Failed to load sandbox details');
    } finally {
      setLoading(false);
    }
  }, [sandboxId]);

  const loadLogs = useCallback(async (prev: boolean) => {
    if (!sandboxId) return;
    setLogsLoading(true);
    try {
      const data = await api.adminSandboxes.logs(sandboxId, { tailLines: 300, previous: prev });
      setLogs(data);
    } catch (e) {
      setLogs({ sandboxId, previous: prev, logs: e instanceof Error ? e.message : 'Failed to load logs' });
    } finally {
      setLogsLoading(false);
    }
  }, [sandboxId]);

  useEffect(() => {
    if (!sandboxId) {
      setDetail(null);
      setLogs(null);
      setConfirmDelete(false);
      return;
    }
    setTab('diagnostics');
    setPreviousLogs(false);
    setConfirmDelete(false);
    setForceDelete(false);
    void loadDetail();
  }, [sandboxId, loadDetail]);

  useEffect(() => {
    if (sandboxId && tab === 'logs') {
      void loadLogs(previousLogs);
    }
  }, [sandboxId, tab, previousLogs, loadLogs]);

  if (!sandboxId) return null;

  const sb = detail?.sandbox;
  const isDangling = sb?.reconciliationState === 'DANGLING_BINDING';
  const failMeta = getFailureMeta(sb?.failureCode);
  const ttl = formatRemainingTtl(sb?.shutdownTime);
  const memPercent =
    sb?.memoryUsageBytes != null && sb?.memoryLimitBytes != null && sb.memoryLimitBytes > 0
      ? Math.min(100, Math.round((sb.memoryUsageBytes / sb.memoryLimitBytes) * 100))
      : null;

  async function handleSnapshot() {
    if (!sandboxId) return;
    setBusyAction('snapshot');
    setError('');
    try {
      const res = await api.adminSandboxes.captureSnapshot(sandboxId);
      if (!res.success) {
        setError(res.message || 'Snapshot failed');
      } else {
        onActionDone(res.message || 'Snapshot captured');
        await loadDetail();
      }
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Snapshot failed');
    } finally {
      setBusyAction('');
    }
  }

  async function handleRenew() {
    if (!sandboxId) return;
    setBusyAction('renew');
    setError('');
    try {
      const res = await api.adminSandboxes.renew(sandboxId, 3600);
      onActionDone(res.message || 'TTL extended by 1h');
      await loadDetail();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Renew failed');
    } finally {
      setBusyAction('');
    }
  }

  async function handleDelete() {
    if (!sandboxId) return;
    setBusyAction('delete');
    setError('');
    try {
      const res = await api.adminSandboxes.delete(sandboxId, {
        snapshotBeforeDelete: snapBeforeDelete,
        force: forceDelete,
      });
      if (!res.success) {
        setError(res.message || 'Delete aborted');
        return;
      }
      setConfirmDelete(false);
      onActionDone(res.message || `Deleted ${sandboxId}`);
      onClose();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Delete failed');
    } finally {
      setBusyAction('');
    }
  }

  return (
    <div className="fixed inset-0 z-50 flex justify-end" style={{ background: 'rgba(0,0,0,0.45)' }} onClick={onClose}>
      <aside
        className="w-full max-w-3xl h-full overflow-y-auto p-6 pb-20 shadow-xl flex flex-col gap-5"
        style={{ background: 'var(--color-bg-primary)', color: 'var(--color-text-primary)', borderLeft: '1px solid var(--color-border)' }}
        onClick={e => e.stopPropagation()}
        aria-label="Sandbox detail drawer"
      >
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0">
            <div className="flex items-center gap-2 flex-wrap">
              <h2 className="text-lg font-semibold font-mono truncate">{sandboxId}</h2>
              {sb?.kind && (
                <span className="text-xs px-2 py-0.5 rounded-full" style={badgeStyle('neutral')}>
                  {sb.kind}
                </span>
              )}
              {sb?.reconciliationState && sb.reconciliationState !== 'BOUND' && (
                <span
                  className="text-xs px-2 py-0.5 rounded-full"
                  style={badgeStyle(
                    sb.reconciliationState === 'WORKSPACE' || sb.reconciliationState === 'SYSTEM'
                      ? 'info'
                      : 'warn',
                  )}
                >
                  {sb.reconciliationState}
                </span>
              )}
              {sb?.turnActive && (
                <span className="text-xs px-2 py-0.5 rounded-full font-medium" style={badgeStyle('info')}>
                  Active Turn
                </span>
              )}
              {failMeta && (
                <span className="text-xs px-2 py-0.5 rounded-full font-medium" style={badgeStyle(failMeta.tone)}>
                  {failMeta.label}
                </span>
              )}
            </div>
            {sb?.sessionId && (
              <p className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                Session: <span className="font-mono">{sb.sessionId}</span>
                {sb.userId && <> · User: <span className="font-mono">{sb.userId}</span></>}
                {' · '}
                <Link to={`/traces?q=${encodeURIComponent(sb.sessionId)}`} className="underline">
                  View Traces
                </Link>
              </p>
            )}
          </div>
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={() => void loadDetail()}
              className="p-1.5 rounded-lg"
              style={{ background: 'var(--color-bg-tertiary)' }}
              title="Refresh details"
            >
              <RefreshCw size={15} className={loading ? 'animate-spin' : ''} />
            </button>
            <button
              type="button"
              onClick={onClose}
              className="p-1.5 rounded-lg"
              style={{ background: 'var(--color-bg-tertiary)' }}
              aria-label="Close detail drawer"
            >
              <X size={16} />
            </button>
          </div>
        </div>

        {error && (
          <div className="text-sm px-3 py-2 rounded-lg" style={badgeStyle('danger')}>
            {error}
          </div>
        )}

        {(failMeta || (sb?.oomKillCount ?? 0) > 0 || (sb?.restartCount ?? 0) > 0) && (
          <div className="rounded-lg p-3.5 flex items-start gap-3" style={badgeStyle(failMeta?.tone === 'info' ? 'info' : 'danger')}>
            <AlertTriangle size={18} className="shrink-0 mt-0.5" />
            <div className="text-sm space-y-1 min-w-0">
              <div className="font-semibold">
                {failMeta ? failMeta.label : 'Container Restarts / OOM Detected'}
                {sb?.k8sReason && <span className="ml-2 font-mono text-xs opacity-90">({sb.k8sReason})</span>}
                {sb?.exitCode != null && <span className="ml-2 font-mono text-xs">exit={sb.exitCode}</span>}
              </div>
              {sb?.failureSummary && <div className="text-xs opacity-95 break-words">{sb.failureSummary}</div>}
              <div className="text-xs opacity-85 flex flex-wrap gap-3">
                {(sb?.restartCount ?? 0) > 0 && <span>Restarts: {sb?.restartCount}</span>}
                {(sb?.oomKillCount ?? 0) > 0 && <span>Cgroup OOM Kills: {sb?.oomKillCount}</span>}
                {sb?.memoryLimitBytes != null && <span>Memory Limit: {formatBytes(sb.memoryLimitBytes)}</span>}
              </div>
            </div>
          </div>
        )}

        {sb && sb.reconciliationState !== 'HISTORICAL' && (
          <div className="flex items-center gap-2 flex-wrap">
            {!isDangling && (
              <>
                <button
                  type="button"
                  disabled={busyAction !== ''}
                  onClick={() => void handleSnapshot()}
                  className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium"
                  style={{ background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border)' }}
                >
                  <Camera size={13} /> {busyAction === 'snapshot' ? 'Capturing…' : 'Capture Snapshot'}
                </button>
                <button
                  type="button"
                  disabled={busyAction !== ''}
                  onClick={() => void handleRenew()}
                  className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium"
                  style={{ background: 'var(--color-bg-tertiary)', border: '1px solid var(--color-border)' }}
                >
                  <Clock size={13} /> {busyAction === 'renew' ? 'Renewing…' : 'Renew +1h'}
                </button>
              </>
            )}
            {!confirmDelete ? (
              <button
                type="button"
                disabled={busyAction !== ''}
                onClick={() => setConfirmDelete(true)}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium ml-auto"
                style={badgeStyle('danger')}
              >
                <Trash2 size={13} /> {isDangling ? 'Remove Stale Binding' : 'Delete Sandbox'}
              </button>
            ) : (
              <div className="flex items-center gap-2 ml-auto flex-wrap p-2 rounded-lg" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                {!isDangling && (
                  <label className="inline-flex items-center gap-1.5 text-xs">
                    <input
                      type="checkbox"
                      checked={snapBeforeDelete}
                      onChange={e => setSnapBeforeDelete(e.target.checked)}
                    />
                    Snapshot first
                  </label>
                )}
                <label className="inline-flex items-center gap-1.5 text-xs">
                  <input
                    type="checkbox"
                    checked={forceDelete}
                    onChange={e => setForceDelete(e.target.checked)}
                  />
                  Force
                </label>
                <button
                  type="button"
                  disabled={busyAction !== ''}
                  onClick={() => void handleDelete()}
                  className="px-2.5 py-1 rounded text-xs font-medium"
                  style={{ background: '#dc2626', color: '#fff' }}
                >
                  {busyAction === 'delete' ? 'Deleting…' : isDangling ? 'Confirm Remove' : 'Confirm Delete'}
                </button>
                <button
                  type="button"
                  onClick={() => setConfirmDelete(false)}
                  className="px-2 py-1 rounded text-xs"
                  style={{ background: 'var(--color-bg-tertiary)' }}
                >
                  Cancel
                </button>
              </div>
            )}
          </div>
        )}

        {loading && !detail ? (
          <p className="text-sm" style={{ color: 'var(--color-text-secondary)' }}>Loading sandbox diagnostics…</p>
        ) : detail && (
          <>
            {isDangling ? (
              <div className="grid grid-cols-1 sm:grid-cols-3 gap-3 text-xs">
                <div className="p-3 rounded-lg" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                  <div style={{ color: 'var(--color-text-secondary)' }}>Reconciliation State</div>
                  <div className="font-mono mt-1">DANGLING_BINDING</div>
                  <div className="mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>No live pod in cluster</div>
                </div>
                <div className="p-3 rounded-lg" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                  <div style={{ color: 'var(--color-text-secondary)' }}>Last Binding Update</div>
                  <div className="font-mono mt-1">{formatTime(sb?.bindingUpdatedAt)}</div>
                </div>
                <div className="p-3 rounded-lg" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                  <div style={{ color: 'var(--color-text-secondary)' }}>Bound Session</div>
                  <div className="font-mono mt-1 truncate" title={sb?.sessionId || ''}>{sb?.sessionId || '-'}</div>
                </div>
              </div>
            ) : (
              <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 text-xs">
                <div className="p-3 rounded-lg min-w-0" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                  <div style={{ color: 'var(--color-text-secondary)' }}>Pod / Phase</div>
                  <div className="font-mono mt-1 truncate" title={sb?.podName || ''}>{sb?.podName || '-'}</div>
                  <div className="mt-0.5 truncate" style={{ color: 'var(--color-text-secondary)' }} title={sb?.podIp || ''}>
                    {sb?.podPhase || sb?.status || '-'}{sb?.podIp ? ` · ${sb.podIp}` : ''}
                  </div>
                </div>
                <div className="p-3 rounded-lg min-w-0" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                  <div style={{ color: 'var(--color-text-secondary)' }}>Memory (cgroup)</div>
                  <div className="font-mono mt-1">
                    {formatBytes(sb?.memoryUsageBytes)} / {formatBytes(sb?.memoryLimitBytes)}
                  </div>
                  {memPercent != null && (
                    <div className="w-full h-1.5 rounded-full mt-1.5 overflow-hidden" style={{ background: 'var(--color-bg-tertiary)' }}>
                      <div
                        className="h-full rounded-full"
                        style={{
                          width: `${memPercent}%`,
                          background: memPercent >= 90 ? '#dc2626' : memPercent >= 75 ? '#d97706' : '#2563eb',
                        }}
                      />
                    </div>
                  )}
                </div>
                <div className="p-3 rounded-lg min-w-0" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                  <div style={{ color: 'var(--color-text-secondary)' }}>Disk Free &amp; Tasks</div>
                  <div className="font-mono mt-1 space-y-0.5">
                    <div>/ws: {formatBytes(detail.workspaceAvailBytes)}</div>
                    <div>/tmp: {formatBytes(detail.tmpAvailBytes)}</div>
                  </div>
                  <div className="mt-1" style={{ color: 'var(--color-text-secondary)' }}>
                    Jobs: {sb?.runningAsyncTasks ?? 0}/{detail.maxAsyncTasks ?? '-'} · Up {formatDuration(detail.uptimeSeconds)}
                  </div>
                </div>
                <div className="p-3 rounded-lg min-w-0" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                  <div style={{ color: 'var(--color-text-secondary)' }}>TTL &amp; Runtime</div>
                  <div className="mt-1" style={{ color: ttl.expired ? '#dc2626' : ttl.soon ? '#d97706' : undefined }}>{ttl.text}</div>
                  <div
                    className="mt-0.5 font-mono truncate"
                    style={{ color: 'var(--color-text-secondary)' }}
                    title={[detail.runtimeVersion ? `v${detail.runtimeVersion}` : null, sb?.nodeName].filter(Boolean).join(' · ')}
                  >
                    {detail.runtimeVersion ? `v${detail.runtimeVersion}` : '-'}
                    {sb?.nodeName ? ` · ${sb.nodeName}` : ''}
                  </div>
                </div>
              </div>
            )}

            {detail.containers.length > 0 && (
              <div className="rounded-lg p-3.5 space-y-2" style={{ background: 'var(--color-bg-secondary)', border: '1px solid var(--color-border)' }}>
                <h3 className="text-xs font-semibold uppercase tracking-wide" style={{ color: 'var(--color-text-secondary)' }}>
                  Container Termination & Restart State
                </h3>
                <div className="space-y-2">
                  {detail.containers.map((c, idx) => (
                    <div key={`${c.name || 'c'}-${idx}`} className="text-xs p-2.5 rounded border" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-primary)' }}>
                      <div className="flex items-center justify-between gap-2 flex-wrap">
                        <span className="font-mono font-medium">{c.name}</span>
                        <div className="flex items-center gap-2 flex-wrap">
                          <span className="px-1.5 py-0.5 rounded" style={badgeStyle(c.ready ? 'ok' : 'warn')}>
                            {c.ready ? 'Ready' : 'Not Ready'}
                          </span>
                          <span className="px-1.5 py-0.5 rounded" style={badgeStyle((c.restartCount ?? 0) > 0 ? 'danger' : 'neutral')}>
                            Restarts: {c.restartCount ?? 0}
                          </span>
                          {c.exitCode != null && (
                            <span className="font-mono px-1.5 py-0.5 rounded" style={badgeStyle(c.exitCode === 0 ? 'neutral' : 'danger')}>
                              Exit {c.exitCode}
                            </span>
                          )}
                        </div>
                      </div>
                      {(c.terminatedReason || c.lastTerminatedReason || c.waitingReason) && (
                        <div className="mt-1.5 space-y-0.5" style={{ color: '#dc2626' }}>
                          {c.waitingReason && <div>Waiting: <strong>{c.waitingReason}</strong> {c.waitingMessage}</div>}
                          {c.terminatedReason && <div>Terminated: <strong>{c.terminatedReason}</strong> {c.terminatedMessage}</div>}
                          {c.lastTerminatedReason && (
                            <div>
                              Last Terminated: <strong>{c.lastTerminatedReason}</strong>
                              {c.finishedAt && <span className="ml-2 opacity-80">at {formatTime(c.finishedAt)}</span>}
                            </div>
                          )}
                        </div>
                      )}
                    </div>
                  ))}
                </div>
              </div>
            )}

            <div className="flex items-center gap-2 border-b pb-2" style={{ borderColor: 'var(--color-border)' }}>
              <button
                type="button"
                onClick={() => setTab('diagnostics')}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium"
                style={tab === 'diagnostics' ? badgeStyle('info') : { color: 'var(--color-text-secondary)' }}
              >
                <FileText size={13} /> Diagnostics & Events ({detail.events.length + detail.k8sEvents.length})
              </button>
              <button
                type="button"
                onClick={() => setTab('logs')}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium"
                style={tab === 'logs' ? badgeStyle('info') : { color: 'var(--color-text-secondary)' }}
              >
                <Terminal size={13} /> Container Logs
              </button>
              <button
                type="button"
                onClick={() => setTab('snapshots')}
                className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg text-xs font-medium"
                style={tab === 'snapshots' ? badgeStyle('info') : { color: 'var(--color-text-secondary)' }}
              >
                <Camera size={13} /> Snapshots ({detail.snapshots.length})
              </button>
            </div>

            {tab === 'diagnostics' && (
              <div className="space-y-4">
                <div>
                  <h4 className="text-xs font-semibold uppercase tracking-wide mb-2" style={{ color: 'var(--color-text-secondary)' }}>
                    Kubernetes Events ({detail.k8sEvents.length})
                  </h4>
                  {detail.k8sEvents.length === 0 ? (
                    <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>No recent Kubernetes events for this pod.</p>
                  ) : (
                    <div className="space-y-1.5">
                      {detail.k8sEvents.map((ev, idx) => (
                        <div key={idx} className="text-xs p-2.5 rounded border" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
                          <div className="flex items-center justify-between gap-2">
                            <span className="font-medium" style={ev.type === 'Warning' ? { color: '#dc2626' } : undefined}>
                              [{ev.type || 'Normal'}] {ev.reason} {ev.count && ev.count > 1 ? `×${ev.count}` : ''}
                            </span>
                            <span style={{ color: 'var(--color-text-secondary)' }}>{formatTime(ev.lastTimestamp)}</span>
                          </div>
                          <div className="mt-1 break-words" style={{ color: 'var(--color-text-secondary)' }}>{ev.message}</div>
                        </div>
                      ))}
                    </div>
                  )}
                </div>

                <div>
                  <h4 className="text-xs font-semibold uppercase tracking-wide mb-2" style={{ color: 'var(--color-text-secondary)' }}>
                    Persisted Lifecycle & Failure Timeline ({detail.events.length})
                  </h4>
                  {detail.events.length === 0 ? (
                    <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>No recorded lifecycle events for this sandbox yet.</p>
                  ) : (
                    <div className="space-y-2">
                      {detail.events.map(ev => {
                        const fm = getFailureMeta(ev.failureCode);
                        const expanded = expandedEventId === ev.id;
                        return (
                          <div key={ev.id} className="text-xs p-2.5 rounded border" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
                            <div className="flex items-center justify-between gap-2 flex-wrap">
                              <div className="flex items-center gap-1.5 flex-wrap">
                                <span className="px-1.5 py-0.5 rounded font-mono" style={badgeStyle(ev.severity === 'ERROR' ? 'danger' : ev.severity === 'WARN' ? 'warn' : 'neutral')}>
                                  {ev.eventType}
                                </span>
                                {fm && (
                                  <span className="px-1.5 py-0.5 rounded font-medium" style={badgeStyle(fm.tone)}>
                                    {fm.label}
                                  </span>
                                )}
                                {ev.exitCode != null && <span className="font-mono">exit={ev.exitCode}</span>}
                                {ev.k8sReason && <span className="font-mono">({ev.k8sReason})</span>}
                              </div>
                              <span style={{ color: 'var(--color-text-secondary)' }}>{formatTime(ev.createdAt)}</span>
                            </div>
                            <div className="mt-1 break-words">{ev.summary}</div>
                            <div className="mt-1 flex items-center gap-3" style={{ color: 'var(--color-text-secondary)' }}>
                              {ev.serverPod && <span>server: {ev.serverPod}</span>}
                              {ev.actorUserId && <span>actor: {ev.actorUserId}</span>}
                              {ev.detailJson && (
                                <button
                                  type="button"
                                  className="underline"
                                  onClick={() => setExpandedEventId(expanded ? null : ev.id)}
                                >
                                  {expanded ? 'Hide detail JSON' : 'Show detail JSON'}
                                </button>
                              )}
                            </div>
                            {expanded && ev.detailJson && (
                              <pre className="mt-2 p-2 rounded overflow-x-auto text-[11px]" style={{ background: 'var(--color-bg-primary)' }}>
                                {ev.detailJson}
                              </pre>
                            )}
                          </div>
                        );
                      })}
                    </div>
                  )}
                </div>
              </div>
            )}

            {tab === 'logs' && (
              <div className="space-y-2">
                <div className="flex items-center justify-between gap-2 flex-wrap">
                  <div className="flex items-center gap-2">
                    <button
                      type="button"
                      onClick={() => setPreviousLogs(false)}
                      className="px-2.5 py-1 rounded text-xs font-medium"
                      style={!previousLogs ? badgeStyle('info') : badgeStyle('neutral')}
                    >
                      Current Container
                    </button>
                    <button
                      type="button"
                      onClick={() => setPreviousLogs(true)}
                      className="px-2.5 py-1 rounded text-xs font-medium"
                      style={previousLogs ? badgeStyle('danger') : badgeStyle('neutral')}
                    >
                      Previous (Before OOM / Crash)
                    </button>
                  </div>
                  <button
                    type="button"
                    onClick={() => void loadLogs(previousLogs)}
                    className="inline-flex items-center gap-1 px-2.5 py-1 rounded text-xs"
                    style={{ background: 'var(--color-bg-tertiary)' }}
                  >
                    <RefreshCw size={12} className={logsLoading ? 'animate-spin' : ''} /> Reload
                  </button>
                </div>
                <pre
                  className="p-3 rounded-lg text-[11px] leading-relaxed overflow-auto max-h-96 font-mono whitespace-pre-wrap break-words"
                  style={{ background: '#0f172a', color: '#e2e8f0' }}
                >
                  {logsLoading ? 'Loading logs…' : logs?.logs || 'No log output.'}
                </pre>
              </div>
            )}

            {tab === 'snapshots' && (
              <div className="space-y-2">
                {detail.snapshots.length === 0 ? (
                  <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>No snapshots recorded for this session.</p>
                ) : (
                  detail.snapshots.map(snap => (
                    <div key={snap.id} className="text-xs p-3 rounded-lg border flex items-center justify-between gap-2 flex-wrap" style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
                      <div>
                        <div className="font-mono font-medium">{snap.id}</div>
                        <div className="mt-0.5" style={{ color: 'var(--color-text-secondary)' }}>
                          Epoch {snap.epoch ?? '-'} · {formatBytes(snap.sizeBytes)} · {snap.fileCount ?? 0} files · v{snap.runtimeVersion || '-'}
                        </div>
                      </div>
                      <div className="text-right">
                        <span className="px-2 py-0.5 rounded-full" style={badgeStyle(snap.status === 'AVAILABLE' ? 'ok' : 'neutral')}>
                          {snap.status}
                        </span>
                        <div className="mt-1" style={{ color: 'var(--color-text-secondary)' }}>{formatTime(snap.createdAt)}</div>
                      </div>
                    </div>
                  ))
                )}
              </div>
            )}
          </>
        )}
      </aside>
    </div>
  );
}

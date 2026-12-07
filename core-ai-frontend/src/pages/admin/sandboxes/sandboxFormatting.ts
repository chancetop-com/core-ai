export interface FailureBadgeMeta {
  label: string;
  tone: 'danger' | 'warn' | 'info';
}

export const FAILURE_CODE_META: Record<string, FailureBadgeMeta> = {
  CONTAINER_OOM_KILLED: { label: 'OOMKilled (Container)', tone: 'danger' },
  SUBPROCESS_OOM_KILLED: { label: 'OOMKilled (Subprocess)', tone: 'danger' },
  DISK_FULL: { label: 'Disk Full (ENOSPC)', tone: 'danger' },
  POD_EVICTED: { label: 'Pod Evicted', tone: 'danger' },
  POD_UNSCHEDULABLE: { label: 'Unschedulable', tone: 'warn' },
  IMAGE_PULL_ERROR: { label: 'Image Pull Error', tone: 'danger' },
  CRASH_LOOP: { label: 'CrashLoop', tone: 'danger' },
  POD_GONE: { label: 'Pod Missing', tone: 'warn' },
  QUOTA_EXCEEDED: { label: 'Quota Exceeded', tone: 'warn' },
  WARM_POOL_EXHAUSTED: { label: 'WarmPool Exhausted', tone: 'warn' },
  CREATE_TIMEOUT: { label: 'Create Timeout', tone: 'danger' },
  PROVIDER_ERROR: { label: 'Provider Error', tone: 'danger' },
  RUNTIME_UNREACHABLE: { label: 'Runtime Unreachable', tone: 'danger' },
  RUNTIME_TIMEOUT: { label: 'Tool Timeout', tone: 'warn' },
  SNAPSHOT_CAPTURE_FAILED: { label: 'Snapshot Failed', tone: 'warn' },
  SNAPSHOT_RESTORE_DEGRADED: { label: 'Restore Degraded', tone: 'warn' },
  TTL_EXPIRED: { label: 'TTL Expired', tone: 'info' },
  IDLE_EVICTED: { label: 'Idle Evicted', tone: 'info' },
  MEMORY_EVICTED: { label: 'Memory Evicted', tone: 'warn' },
  ADMIN_RELEASED: { label: 'Admin Deleted', tone: 'info' },
};

export const FAILURE_CODE_OPTIONS = Object.entries(FAILURE_CODE_META).map(([code, meta]) => ({
  code,
  label: meta.label,
}));

export function getFailureMeta(code?: string | null): FailureBadgeMeta | null {
  if (!code) return null;
  return FAILURE_CODE_META[code] ?? { label: code, tone: 'warn' };
}

export function badgeStyle(tone: 'danger' | 'warn' | 'ok' | 'info' | 'neutral') {
  switch (tone) {
    case 'danger':
      return { background: 'rgba(220, 38, 38, 0.14)', color: '#dc2626', border: '1px solid rgba(220, 38, 38, 0.35)' };
    case 'warn':
      return { background: 'rgba(217, 119, 6, 0.14)', color: '#d97706', border: '1px solid rgba(217, 119, 6, 0.35)' };
    case 'ok':
      return { background: 'rgba(22, 163, 74, 0.14)', color: '#16a34a', border: '1px solid rgba(22, 163, 74, 0.3)' };
    case 'info':
      return { background: 'rgba(37, 99, 235, 0.12)', color: '#2563eb', border: '1px solid rgba(37, 99, 235, 0.28)' };
    default:
      return { background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)', border: '1px solid var(--color-border)' };
  }
}

export function formatBytes(bytes?: number | null): string {
  if (bytes == null || bytes < 0) return '-';
  if (bytes < 1024) return `${bytes} B`;
  const kib = bytes / 1024;
  if (kib < 1024) return `${kib.toFixed(0)} KiB`;
  const mib = kib / 1024;
  if (mib < 1024) return `${mib.toFixed(mib >= 100 ? 0 : 1)} MiB`;
  const gib = mib / 1024;
  return `${gib.toFixed(2)} GiB`;
}

export function parseIsoDate(iso?: string | null): Date | null {
  if (!iso) return null;
  const normalized = iso.replace(/\[[^\]]+\]$/, '');
  const d = new Date(normalized);
  return Number.isNaN(d.getTime()) ? null : d;
}

export function formatTime(iso?: string | null): string {
  if (!iso) return '-';
  const d = parseIsoDate(iso);
  if (!d) return iso;
  return d.toLocaleString();
}

export function formatRemainingTtl(shutdownIso?: string | null): { text: string; expired: boolean; soon: boolean } {
  if (!shutdownIso) return { text: '-', expired: false, soon: false };
  const d = parseIsoDate(shutdownIso);
  if (!d) return { text: shutdownIso, expired: false, soon: false };
  const diffSec = Math.floor((d.getTime() - Date.now()) / 1000);
  if (diffSec <= 0) return { text: `Expired ${formatDuration(-diffSec)} ago`, expired: true, soon: true };
  return { text: `${formatDuration(diffSec)} left`, expired: false, soon: diffSec < 600 };
}

export function formatDuration(seconds?: number | null): string {
  if (seconds == null || seconds < 0) return '-';
  const s = Math.floor(seconds);
  if (s < 60) return `${s}s`;
  const m = Math.floor(s / 60);
  if (m < 60) return `${m}m ${s % 60}s`;
  const h = Math.floor(m / 60);
  if (h < 24) return `${h}h ${m % 60}m`;
  const d = Math.floor(h / 24);
  return `${d}d ${h % 24}h`;
}

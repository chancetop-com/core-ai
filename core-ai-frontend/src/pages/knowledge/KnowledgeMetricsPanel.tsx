import { useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  Activity,
  AlertTriangle,
  Archive,
  CheckCircle2,
  ClipboardCheck,
  ExternalLink,
  GitCompare,
  Pin,
  Sparkles,
} from 'lucide-react';
import type { KnowledgeBaseView, KnowledgeDocumentSummaryView } from '../../api/knowledge';
import { computeSpaceHealth } from './tree';

type DiagnosticFilter = 'all' | 'stale' | 'zombie' | 'top';

interface Props {
  base: KnowledgeBaseView;
  documents: KnowledgeDocumentSummaryView[];
  canEdit: boolean;
  onOpenDoc: (docId: string, edit?: boolean) => void;
  onVerifyDoc: (docId: string) => Promise<void>;
  onArchiveDoc: (docId: string) => Promise<void>;
}

export default function KnowledgeMetricsPanel({
  base,
  documents,
  canEdit,
  onOpenDoc,
  onVerifyDoc,
  onArchiveDoc,
}: Props) {
  const navigate = useNavigate();
  const [filter, setFilter] = useState<DiagnosticFilter>('all');
  const [busyId, setBusyId] = useState<string | null>(null);

  const health = useMemo(() => computeSpaceHealth(documents), [documents]);
  const pinnedRatio = base.pinned_budget > 0 ? Math.min(100, Math.round((health.pinnedChars / base.pinned_budget) * 100)) : 0;

  const diagnosticRows = useMemo(() => {
    type Row = {
      id: string;
      kind: 'stale' | 'zombie' | 'top';
      badge: string;
      badgeColor: string;
      badgeBg: string;
      doc: KnowledgeDocumentSummaryView;
      detail: string;
    };
    const rows: Row[] = [];
    for (const d of health.staleDocs) {
      rows.push({
        id: `stale:${d.id}`,
        kind: 'stale',
        badge: 'STALE',
        badgeColor: 'var(--color-warning)',
        badgeBg: 'var(--color-warning-bg)',
        doc: d,
        detail: `Past stale_after (${d.stale_after || '-'}) · ${d.read_count} reads`,
      });
    }
    for (const d of health.zombieDocs) {
      rows.push({
        id: `zombie:${d.id}`,
        kind: 'zombie',
        badge: 'UNREAD 30D+',
        badgeColor: 'var(--color-text-secondary)',
        badgeBg: 'var(--color-bg-tertiary)',
        doc: d,
        detail: d.last_read_at
          ? `Last read ${new Date(d.last_read_at).toLocaleDateString()} · ${d.read_count} total reads`
          : '0 reads since published 30+ days ago',
      });
    }
    for (const d of health.topReadDocs) {
      rows.push({
        id: `top:${d.id}`,
        kind: 'top',
        badge: 'HIGH TRAFFIC',
        badgeColor: 'var(--color-success)',
        badgeBg: 'var(--color-success-bg)',
        doc: d,
        detail: `${d.read_count} reads · ${d.char_count} chars · evaluate for Skill promotion if reused across workflows`,
      });
    }
    if (filter === 'all') return rows;
    return rows.filter(r => r.kind === filter);
  }, [health, filter]);

  const runAction = async (docId: string, fn: () => Promise<void>) => {
    setBusyId(docId);
    try {
      await fn();
    } finally {
      setBusyId(null);
    }
  };

  return (
    <div className="p-6 max-w-5xl mx-auto space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="text-base font-semibold flex items-center gap-2">
            <Activity size={17} style={{ color: 'var(--color-primary)' }} />
            Evaluation &amp; Insights · {base.name}
          </h2>
          <p className="text-xs mt-1" style={{ color: 'var(--color-text-secondary)' }}>
            Track which documents are used, diagnose stale or unused pages, and link to controlled causal evaluations.
          </p>
        </div>
        <div className="flex gap-2">
          <button
            type="button"
            onClick={() => navigate('/experiments/evaluations')}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border text-xs cursor-pointer hover:border-[var(--color-primary)]"
            style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}
          >
            <ClipboardCheck size={13} /> Evaluations <ExternalLink size={11} />
          </button>
          <button
            type="button"
            onClick={() => navigate('/experiments/agent-comparison')}
            className="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-lg border text-xs cursor-pointer hover:border-[var(--color-primary)]"
            style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}
          >
            <GitCompare size={13} /> Blind Comparison <ExternalLink size={11} />
          </button>
        </div>
      </div>

      {/* Live Phase 1 KPI Strip */}
      <div className="grid grid-cols-2 lg:grid-cols-5 gap-3">
        <div className="p-3.5 rounded-xl border" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <div className="text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>Published Docs</div>
          <div className="text-xl font-bold mt-1">{health.publishedDocs}</div>
          <div className="text-[11px] mt-1" style={{ color: 'var(--color-text-muted)' }}>
            {health.draftDocs} draft · {health.externalDocs} Git synced
          </div>
        </div>
        <div className="p-3.5 rounded-xl border" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <div className="text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>Document Reads (L2)</div>
          <div className="text-xl font-bold mt-1">{health.totalReads}</div>
          <div className="text-[11px] mt-1" style={{ color: 'var(--color-text-muted)' }}>
            Live counter from documents.read_count
          </div>
        </div>
        <div className="p-3.5 rounded-xl border" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <div className="text-[11px] flex items-center gap-1" style={{ color: 'var(--color-text-secondary)' }}>
            <Pin size={11} /> Pinned Budget
          </div>
          <div className="text-xl font-bold mt-1" style={{ color: pinnedRatio > 90 ? 'var(--color-warning)' : 'var(--color-text)' }}>
            {pinnedRatio}%
          </div>
          <div className="text-[11px] mt-1" style={{ color: 'var(--color-text-muted)' }}>
            {health.pinnedChars} / {base.pinned_budget} chars ({health.pinnedDocs.length} docs)
          </div>
        </div>
        <div
          className="p-3.5 rounded-xl border"
          style={{
            background: 'var(--color-bg-secondary)',
            borderColor: health.staleDocs.length > 0 ? 'var(--color-warning)' : 'var(--color-border)',
          }}
        >
          <div className="text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>Stale Docs</div>
          <div className="text-xl font-bold mt-1" style={{ color: health.staleDocs.length > 0 ? 'var(--color-warning)' : 'var(--color-success)' }}>
            {health.staleDocs.length}
          </div>
          <div className="text-[11px] mt-1" style={{ color: 'var(--color-text-muted)' }}>
            {health.staleDocs.length > 0 ? 'Needs 1-click Verify or update' : 'All verified within cycle'}
          </div>
        </div>
        <div className="p-3.5 rounded-xl border" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <div className="text-[11px]" style={{ color: 'var(--color-text-secondary)' }}>Unread 30d+</div>
          <div className="text-xl font-bold mt-1">{health.zombieDocs.length}</div>
          <div className="text-[11px] mt-1" style={{ color: 'var(--color-text-muted)' }}>
            Candidates to merge or archive
          </div>
        </div>
      </div>

      {/* Actionable Document Diagnostics */}
      <div className="rounded-xl border overflow-hidden" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
        <div className="px-4 py-3 border-b flex flex-wrap items-center justify-between gap-2" style={{ borderColor: 'var(--color-border)' }}>
          <span className="text-xs font-semibold">Actionable Document Diagnostics</span>
          <div className="flex flex-wrap gap-1.5 text-[11px]">
            {([
              ['all', `All (${health.staleDocs.length + health.zombieDocs.length + health.topReadDocs.length})`],
              ['stale', `Stale (${health.staleDocs.length})`],
              ['zombie', `Unread 30d+ (${health.zombieDocs.length})`],
              ['top', `Top Read (${health.topReadDocs.length})`],
            ] as const).map(([key, label]) => (
              <button
                key={key}
                type="button"
                onClick={() => setFilter(key)}
                className="px-2.5 py-1 rounded-full border cursor-pointer"
                style={{
                  borderColor: filter === key ? 'var(--color-primary)' : 'var(--color-border)',
                  background: filter === key ? 'var(--color-primary-bg)' : 'transparent',
                  color: filter === key ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                }}
              >
                {label}
              </button>
            ))}
          </div>
        </div>

        {diagnosticRows.length === 0 ? (
          <div className="py-10 text-center text-xs" style={{ color: 'var(--color-text-muted)' }}>
            <CheckCircle2 size={20} className="mx-auto mb-2 opacity-60" style={{ color: 'var(--color-success)' }} />
            No items in this bucket yet.
          </div>
        ) : (
          <div className="divide-y" style={{ borderColor: 'var(--color-border)' }}>
            {diagnosticRows.map(row => (
              <div key={row.id} className="px-4 py-3 flex flex-wrap items-center justify-between gap-3 text-xs">
                <div className="min-w-0 space-y-0.5">
                  <div className="flex items-center gap-2 flex-wrap">
                    <span className="px-2 py-0.5 rounded-full text-[10px] font-semibold" style={{ background: row.badgeBg, color: row.badgeColor }}>
                      {row.badge}
                    </span>
                    <button
                      type="button"
                      onClick={() => onOpenDoc(row.doc.id)}
                      className="font-medium hover:underline cursor-pointer truncate"
                      style={{ color: 'var(--color-text)' }}
                    >
                      {row.doc.title || row.doc.path}
                    </button>
                    <span className="font-mono text-[11px]" style={{ color: 'var(--color-text-muted)' }}>
                      {row.doc.path}
                    </span>
                  </div>
                  <div style={{ color: 'var(--color-text-secondary)' }}>{row.detail}</div>
                </div>
                <div className="flex items-center gap-1.5 shrink-0">
                  {row.kind === 'stale' && canEdit && (
                    <button
                      type="button"
                      disabled={busyId === row.doc.id}
                      onClick={() => runAction(row.doc.id, () => onVerifyDoc(row.doc.id))}
                      className="px-2.5 py-1 rounded-lg font-medium text-white cursor-pointer disabled:opacity-60"
                      style={{ background: 'var(--color-primary)' }}
                    >
                      Verify Valid
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => onOpenDoc(row.doc.id, row.kind === 'stale' && canEdit && row.doc.managed_by === 'NATIVE')}
                    className="px-2.5 py-1 rounded-lg border cursor-pointer"
                    style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
                  >
                    Open
                  </button>
                  {row.kind === 'zombie' && canEdit && row.doc.managed_by === 'NATIVE' && (
                    <button
                      type="button"
                      disabled={busyId === row.doc.id}
                      onClick={() => runAction(row.doc.id, () => onArchiveDoc(row.doc.id))}
                      className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg border cursor-pointer disabled:opacity-60"
                      style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
                    >
                      <Archive size={12} /> Archive
                    </button>
                  )}
                </div>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* Phase 2 / 4 Usage Funnel, Blind Spots & Causal Proof Readiness */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-3.5">
        <div className="p-4 rounded-xl border space-y-2.5" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <div className="flex items-center justify-between">
            <span className="text-xs font-semibold flex items-center gap-1.5">
              <Sparkles size={14} style={{ color: 'var(--color-primary)' }} />
              4-Stage Usage Funnel &amp; Attribution
            </span>
            <span className="text-[11px] px-2 py-0.5 rounded-full" style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
              Phase 2 / 4 Telemetry
            </span>
          </div>
          <p className="text-xs leading-relaxed" style={{ color: 'var(--color-text-secondary)' }}>
            Once retrieval (`search_logs`) and `doc_usage_daily` telemetry are enabled, this view tracks
            <strong> L1 Surfaced → L2 Read → L3 Cited (kb:doc@vN) → L4 User Clicked</strong>, flags high-citation / negative-feedback poison docs,
            and runs sampled LLM attribution (<code>grounded</code> / <code>used</code> / <code>helpful</code>).
          </p>
        </div>

        <div className="p-4 rounded-xl border space-y-2.5" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <div className="flex items-center justify-between">
            <span className="text-xs font-semibold flex items-center gap-1.5">
              <AlertTriangle size={14} style={{ color: 'var(--color-warning)' }} />
              Zero-Hit Blind Spots &amp; Papercuts
            </span>
            <span className="text-[11px] px-2 py-0.5 rounded-full" style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
              Phase 2 / 4 Search Logs
            </span>
          </div>
          <p className="text-xs leading-relaxed" style={{ color: 'var(--color-text-secondary)' }}>
            Aggregates zero-hit queries from both <strong>Server Chat</strong> and <strong>core-ai-cli</strong> so you can create missing docs in one click,
            plus automatic papercuts (<code>ZERO_HIT_LOOP</code>, <code>READ_WITHOUT_CITE</code>, <code>STALE_CITED</code>, <code>PINNED_OVERFLOW</code>).
          </p>
        </div>
      </div>
    </div>
  );
}

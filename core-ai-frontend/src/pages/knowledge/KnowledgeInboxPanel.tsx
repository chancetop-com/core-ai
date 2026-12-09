import { useMemo, useState } from 'react';
import { Archive, CheckCircle2, Clock, GitPullRequest, Inbox } from 'lucide-react';
import type { KnowledgeDocumentSummaryView } from '../../api/knowledge';

interface Props {
  documents: KnowledgeDocumentSummaryView[];
  canEdit: boolean;
  onOpenDoc: (docId: string, edit?: boolean) => void;
  onVerifyDoc: (docId: string) => Promise<void>;
  onArchiveDoc: (docId: string) => Promise<void>;
}

export default function KnowledgeInboxPanel({
  documents,
  canEdit,
  onOpenDoc,
  onVerifyDoc,
  onArchiveDoc,
}: Props) {
  const [tab, setTab] = useState<'stale' | 'proposals'>('stale');
  const [busyId, setBusyId] = useState<string | null>(null);

  const staleDocs = useMemo(
    () => documents
      .filter(d => d.status !== 'ARCHIVED' && d.stale)
      .sort((a, b) => (b.read_count || 0) - (a.read_count || 0)),
    [documents],
  );

  const run = async (docId: string, fn: () => Promise<void>) => {
    setBusyId(docId);
    try {
      await fn();
    } finally {
      setBusyId(null);
    }
  };

  return (
    <div className="p-6 max-w-4xl mx-auto space-y-5">
      <div className="flex items-center justify-between border-b pb-3" style={{ borderColor: 'var(--color-border)' }}>
        <div className="flex items-center gap-4">
          <button
            type="button"
            onClick={() => setTab('stale')}
            className="pb-2 -mb-3 border-b-2 text-sm font-medium inline-flex items-center gap-1.5 cursor-pointer"
            style={{
              borderColor: tab === 'stale' ? 'var(--color-primary)' : 'transparent',
              color: tab === 'stale' ? 'var(--color-text)' : 'var(--color-text-secondary)',
            }}
          >
            <Clock size={15} />
            Stale Review
            {staleDocs.length > 0 && (
              <span className="px-1.5 py-0.5 rounded-full text-[11px]"
                style={{ background: 'var(--color-warning-bg)', color: 'var(--color-warning)' }}>
                {staleDocs.length}
              </span>
            )}
          </button>
          <button
            type="button"
            onClick={() => setTab('proposals')}
            className="pb-2 -mb-3 border-b-2 text-sm font-medium inline-flex items-center gap-1.5 cursor-pointer"
            style={{
              borderColor: tab === 'proposals' ? 'var(--color-primary)' : 'transparent',
              color: tab === 'proposals' ? 'var(--color-text)' : 'var(--color-text-secondary)',
            }}
          >
            <GitPullRequest size={15} />
            Proposals
          </button>
        </div>
      </div>

      {tab === 'stale' ? (
        staleDocs.length === 0 ? (
          <div className="py-14 rounded-xl border text-center space-y-2"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            <CheckCircle2 size={24} className="mx-auto" style={{ color: 'var(--color-success)' }} />
            <div className="text-sm font-medium">All documents are fresh</div>
            <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              Documents past their verification date will appear here for 1-click renewal.
            </p>
          </div>
        ) : (
          <div className="rounded-xl border divide-y overflow-hidden"
            style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
            {staleDocs.map(doc => (
              <div key={doc.id} className="p-4 flex flex-wrap items-center justify-between gap-3">
                <div className="min-w-0 space-y-1">
                  <div className="flex items-center gap-2 flex-wrap">
                    <button
                      type="button"
                      onClick={() => onOpenDoc(doc.id)}
                      className="text-sm font-medium hover:underline cursor-pointer"
                      style={{ color: 'var(--color-text)' }}
                    >
                      {doc.title || doc.path}
                    </button>
                    <span className="px-2 py-0.5 rounded-full text-[11px]"
                      style={{ background: 'var(--color-warning-bg)', color: 'var(--color-warning)' }}>
                      Due {doc.stale_after}
                    </span>
                    {doc.read_count > 0 && (
                      <span className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
                        {doc.read_count} reads
                      </span>
                    )}
                  </div>
                  <div className="text-xs font-mono" style={{ color: 'var(--color-text-muted)' }}>
                    {doc.path} · last verified {doc.verified_at ? new Date(doc.verified_at).toLocaleDateString() : 'never'}
                  </div>
                </div>
                <div className="flex items-center gap-2 shrink-0 text-xs">
                  {canEdit && (
                    <button
                      type="button"
                      disabled={busyId === doc.id}
                      onClick={() => run(doc.id, () => onVerifyDoc(doc.id))}
                      className="px-3 py-1.5 rounded-lg font-medium text-white cursor-pointer disabled:opacity-60"
                      style={{ background: 'var(--color-primary)' }}
                    >
                      Confirm Still Valid
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => onOpenDoc(doc.id, canEdit && doc.managed_by === 'NATIVE')}
                    className="px-2.5 py-1.5 rounded-lg border cursor-pointer"
                    style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
                  >
                    {canEdit && doc.managed_by === 'NATIVE' ? 'Edit' : 'View'}
                  </button>
                  {canEdit && doc.managed_by === 'NATIVE' && (
                    <button
                      type="button"
                      disabled={busyId === doc.id}
                      onClick={() => run(doc.id, () => onArchiveDoc(doc.id))}
                      className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-lg border cursor-pointer disabled:opacity-60"
                      style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
                    >
                      <Archive size={13} /> Archive
                    </button>
                  )}
                </div>
              </div>
            ))}
          </div>
        )
      ) : (
        <div className="py-14 px-6 rounded-xl border text-center space-y-2.5"
          style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <Inbox size={26} className="mx-auto opacity-55" style={{ color: 'var(--color-text-secondary)' }} />
          <div className="text-sm font-medium">Agent &amp; CLI Proposal Queue (Phase 3)</div>
          <p className="text-xs max-w-md mx-auto leading-relaxed" style={{ color: 'var(--color-text-secondary)' }}>
            Partial-patch proposals submitted by Server Chat Agents or <code>core-ai-cli knowledge propose</code> will appear here with inline diff review,
            optimistic-lock CAS approval, and &gt;10% shrink confirmation.
          </p>
        </div>
      )}
    </div>
  );
}

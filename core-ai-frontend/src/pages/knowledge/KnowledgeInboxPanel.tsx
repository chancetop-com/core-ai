import { useCallback, useEffect, useMemo, useState } from 'react';
import { AlertTriangle, Archive, Check, CheckCircle2, Clock, GitPullRequest, Loader2, RefreshCw, X } from 'lucide-react';
import { ApiRequestError } from '../../api/client';
import {
  knowledgeApi,
  type KnowledgeDocumentSummaryView,
  type KnowledgeProposalStatus,
  type KnowledgeProposalView,
} from '../../api/knowledge';

interface Props {
  kbId: string;
  documents: KnowledgeDocumentSummaryView[];
  canEdit: boolean;
  onOpenDoc: (docId: string, edit?: boolean) => void;
  onVerifyDoc: (docId: string) => Promise<void>;
  onArchiveDoc: (docId: string) => Promise<void>;
  onProposalApproved?: (docId?: string) => Promise<void>;
  onPendingCountChange?: (count: number) => void;
}

const FOURTEEN_DAYS_MS = 14 * 24 * 60 * 60 * 1000;

function isPendingOverdue(proposal: KnowledgeProposalView): boolean {
  if (proposal.status !== 'PENDING' || !proposal.created_at) return false;
  const ageMs = Date.now() - new Date(proposal.created_at).getTime();
  return Number.isFinite(ageMs) && ageMs > FOURTEEN_DAYS_MS;
}

function patchModeStyle(mode: string): { background: string; color: string } {
  if (mode === 'CREATE') return { background: 'rgba(16,185,129,0.14)', color: '#10b981' };
  if (mode === 'APPEND') return { background: 'rgba(59,130,246,0.14)', color: '#3b82f6' };
  return { background: 'rgba(139,92,246,0.14)', color: '#8b5cf6' };
}

function statusStyle(status: KnowledgeProposalStatus): { background: string; color: string } {
  if (status === 'APPROVED') return { background: 'rgba(16,185,129,0.14)', color: '#10b981' };
  if (status === 'REJECTED') return { background: 'rgba(239,68,68,0.14)', color: '#ef4444' };
  return { background: 'var(--color-warning-bg)', color: 'var(--color-warning)' };
}

export default function KnowledgeInboxPanel({
  kbId,
  documents,
  canEdit,
  onOpenDoc,
  onVerifyDoc,
  onArchiveDoc,
  onProposalApproved,
  onPendingCountChange,
}: Props) {
  const [tab, setTab] = useState<'proposals' | 'stale'>('proposals');
  const [busyId, setBusyId] = useState<string | null>(null);
  const [proposals, setProposals] = useState<KnowledgeProposalView[]>([]);
  const [loadingProposals, setLoadingProposals] = useState(true);
  const [proposalFilter, setProposalFilter] = useState<'PENDING' | 'APPROVED' | 'REJECTED' | 'ALL'>('PENDING');
  const [proposalError, setProposalError] = useState('');
  const [reviewNotes, setReviewNotes] = useState<Record<string, string>>({});
  const [shrinkWarning, setShrinkWarning] = useState<Record<string, string>>({});
  const [actionErrors, setActionErrors] = useState<Record<string, string>>({});

  const staleDocs = useMemo(
    () => documents
      .filter(d => d.status !== 'ARCHIVED' && d.stale)
      .sort((a, b) => (b.read_count || 0) - (a.read_count || 0)),
    [documents],
  );

  const loadProposals = useCallback(async () => {
    setLoadingProposals(true);
    setProposalError('');
    try {
      const res = await knowledgeApi.listProposals(kbId, { limit: 100 });
      setProposals(res.proposals || []);
    } catch (err) {
      setProposalError(err instanceof Error ? err.message : 'Failed to load proposals');
    } finally {
      setLoadingProposals(false);
    }
  }, [kbId]);

  useEffect(() => {
    void loadProposals();
  }, [loadProposals]);

  const pendingCount = useMemo(
    () => proposals.filter(p => p.status === 'PENDING').length,
    [proposals],
  );

  useEffect(() => {
    if (!loadingProposals) onPendingCountChange?.(pendingCount);
  }, [loadingProposals, pendingCount, onPendingCountChange]);

  const visibleProposals = useMemo(
    () => proposalFilter === 'ALL' ? proposals : proposals.filter(p => p.status === proposalFilter),
    [proposals, proposalFilter],
  );

  const run = async (id: string, fn: () => Promise<void>) => {
    setBusyId(id);
    try {
      await fn();
    } finally {
      setBusyId(null);
    }
  };

  const handleApprove = async (proposal: KnowledgeProposalView, confirmShrinkage = false) => {
    setActionErrors(prev => ({ ...prev, [proposal.id]: '' }));
    await run(proposal.id, async () => {
      try {
        const updated = await knowledgeApi.approveProposal(kbId, proposal.id, {
          review_note: reviewNotes[proposal.id]?.trim() || undefined,
          confirm_shrinkage: confirmShrinkage || undefined,
        });
        setProposals(prev => prev.map(p => (p.id === updated.id ? updated : p)));
        setShrinkWarning(prev => {
          const next = { ...prev };
          delete next[proposal.id];
          return next;
        });
        await onProposalApproved?.(updated.target_document_id);
      } catch (err) {
        if (err instanceof ApiRequestError && err.errorCode === 'SHRINKAGE_CONFIRMATION_REQUIRED') {
          setShrinkWarning(prev => ({ ...prev, [proposal.id]: err.message }));
        } else {
          setActionErrors(prev => ({
            ...prev,
            [proposal.id]: err instanceof Error ? err.message : 'Failed to approve proposal',
          }));
        }
      }
    });
  };

  const handleReject = async (proposal: KnowledgeProposalView) => {
    setActionErrors(prev => ({ ...prev, [proposal.id]: '' }));
    await run(proposal.id, async () => {
      try {
        const updated = await knowledgeApi.rejectProposal(kbId, proposal.id, {
          review_note: reviewNotes[proposal.id]?.trim() || undefined,
        });
        setProposals(prev => prev.map(p => (p.id === updated.id ? updated : p)));
        setShrinkWarning(prev => {
          const next = { ...prev };
          delete next[proposal.id];
          return next;
        });
      } catch (err) {
        setActionErrors(prev => ({
          ...prev,
          [proposal.id]: err instanceof Error ? err.message : 'Failed to reject proposal',
        }));
      }
    });
  };

  return (
    <div className="p-6 max-w-4xl mx-auto space-y-5">
      <div className="flex items-center justify-between border-b pb-3" style={{ borderColor: 'var(--color-border)' }}>
        <div className="flex items-center gap-4">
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
            {pendingCount > 0 && (
              <span className="px-1.5 py-0.5 rounded-full text-[11px]"
                style={{ background: 'var(--color-primary-bg)', color: 'var(--color-primary)' }}>
                {pendingCount}
              </span>
            )}
          </button>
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
        </div>
        {tab === 'proposals' && (
          <button
            type="button"
            onClick={() => void loadProposals()}
            disabled={loadingProposals}
            className="inline-flex items-center gap-1 text-xs px-2.5 py-1 rounded-lg border cursor-pointer disabled:opacity-50"
            style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
          >
            <RefreshCw size={12} className={loadingProposals ? 'animate-spin' : ''} /> Refresh
          </button>
        )}
      </div>

      {tab === 'proposals' ? (
        <div className="space-y-4">
          <div className="flex items-center gap-2 flex-wrap text-xs">
            {(['PENDING', 'APPROVED', 'REJECTED', 'ALL'] as const).map(status => (
              <button
                key={status}
                type="button"
                onClick={() => setProposalFilter(status)}
                className="px-2.5 py-1 rounded-full border cursor-pointer"
                style={{
                  borderColor: proposalFilter === status ? 'var(--color-primary)' : 'var(--color-border)',
                  background: proposalFilter === status ? 'var(--color-primary-bg)' : 'var(--color-bg-secondary)',
                  color: proposalFilter === status ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                }}
              >
                {status === 'ALL' ? 'All' : status.charAt(0) + status.slice(1).toLowerCase()}
              </button>
            ))}
          </div>

          {proposalError && (
            <div className="p-3 rounded-lg border text-xs"
              style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
              {proposalError}
            </div>
          )}

          {loadingProposals ? (
            <div className="py-12 flex items-center justify-center gap-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
              <Loader2 size={15} className="animate-spin" /> Loading proposals...
            </div>
          ) : visibleProposals.length === 0 ? (
            <div className="py-14 px-6 rounded-xl border text-center space-y-2"
              style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
              <GitPullRequest size={24} className="mx-auto opacity-55" style={{ color: 'var(--color-text-secondary)' }} />
              <div className="text-sm font-medium">No {proposalFilter === 'ALL' ? '' : proposalFilter.toLowerCase() + ' '}proposals</div>
              <p className="text-xs max-w-md mx-auto leading-relaxed" style={{ color: 'var(--color-text-secondary)' }}>
                Change proposals submitted by Chat Agents or <code>core-ai-cli knowledge propose</code> appear here for diff review and version-checked CAS approval.
              </p>
            </div>
          ) : (
            <div className="space-y-3">
              {visibleProposals.map(proposal => {
                const overdue = isPendingOverdue(proposal);
                const warning = shrinkWarning[proposal.id];
                const errMsg = actionErrors[proposal.id];
                const isBusy = busyId === proposal.id;
                return (
                  <div
                    key={proposal.id}
                    className="rounded-xl border overflow-hidden"
                    style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}
                  >
                    <div className="p-4 space-y-2">
                      <div className="flex items-start justify-between gap-3 flex-wrap">
                        <div className="space-y-1 min-w-0">
                          <div className="flex items-center gap-2 flex-wrap">
                            <span className="px-2 py-0.5 rounded text-[11px] font-mono font-medium"
                              style={patchModeStyle(proposal.patch_mode)}>
                              {proposal.patch_mode}
                            </span>
                            <span className="px-2 py-0.5 rounded-full text-[11px] font-medium"
                              style={statusStyle(proposal.status)}>
                              {proposal.status}
                            </span>
                            {overdue && (
                              <span className="px-2 py-0.5 rounded-full text-[11px] font-medium inline-flex items-center gap-1"
                                style={{ background: 'var(--color-warning-bg)', color: 'var(--color-warning)' }}>
                                <AlertTriangle size={11} /> Pending &gt;14d
                              </span>
                            )}
                            {proposal.target_document_id ? (
                              <button
                                type="button"
                                onClick={() => onOpenDoc(proposal.target_document_id!)}
                                className="text-sm font-mono font-medium hover:underline cursor-pointer"
                                style={{ color: 'var(--color-text)' }}
                              >
                                {proposal.target_path}
                              </button>
                            ) : (
                              <span className="text-sm font-mono font-medium" style={{ color: 'var(--color-text)' }}>
                                {proposal.target_path}
                              </span>
                            )}
                            {proposal.base_version != null && (
                              <span className="text-xs font-mono" style={{ color: 'var(--color-text-muted)' }}>
                                @v{proposal.base_version}
                              </span>
                            )}
                          </div>
                          <div className="text-xs" style={{ color: 'var(--color-text)' }}>
                            {proposal.reason}
                          </div>
                          <div className="text-[11px] flex items-center gap-2 flex-wrap" style={{ color: 'var(--color-text-muted)' }}>
                            <span>by {proposal.proposed_by_user_id}</span>
                            <span>·</span>
                            <span>{new Date(proposal.created_at).toLocaleString()}</span>
                            {proposal.heading_path && <><span>·</span><span>§ {proposal.heading_path}</span></>}
                            {proposal.evidence_ref && <><span>·</span><span className="font-mono">{proposal.evidence_ref}</span></>}
                          </div>
                        </div>
                      </div>

                      {/* Diff preview */}
                      <div className="rounded-lg border overflow-hidden text-xs font-mono"
                        style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
                        {proposal.patch_mode === 'REPLACE_SECTION' && proposal.old_text && (
                          <div className="p-2.5 border-b whitespace-pre-wrap break-words"
                            style={{
                              borderColor: 'var(--color-border)',
                              background: 'rgba(239,68,68,0.08)',
                              color: 'var(--color-text)',
                            }}>
                            <div className="text-[10px] font-semibold uppercase mb-1" style={{ color: '#ef4444' }}>
                              - Remove
                            </div>
                            {proposal.old_text}
                          </div>
                        )}
                        <div className="p-2.5 whitespace-pre-wrap break-words"
                          style={{ background: 'rgba(16,185,129,0.08)', color: 'var(--color-text)' }}>
                          <div className="text-[10px] font-semibold uppercase mb-1" style={{ color: '#10b981' }}>
                            {proposal.patch_mode === 'CREATE'
                              ? `+ Create ${proposal.title || proposal.target_path} (${proposal.doc_type})`
                              : proposal.patch_mode === 'APPEND'
                                ? '+ Append'
                                : '+ Replace With'}
                          </div>
                          {proposal.new_text}
                        </div>
                      </div>

                      {warning && (
                        <div className="p-3 rounded-lg border text-xs space-y-2"
                          style={{ borderColor: 'var(--color-warning)', background: 'var(--color-warning-bg)', color: 'var(--color-warning)' }}>
                          <div className="flex items-start gap-2">
                            <AlertTriangle size={14} className="shrink-0 mt-0.5" />
                            <span>{warning}</span>
                          </div>
                          <button
                            type="button"
                            disabled={isBusy}
                            onClick={() => void handleApprove(proposal, true)}
                            className="px-3 py-1 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-50"
                            style={{ background: 'var(--color-warning)' }}
                          >
                            Confirm &amp; Approve (&gt;10% shrink)
                          </button>
                        </div>
                      )}

                      {errMsg && (
                        <div className="p-2.5 rounded-lg border text-xs"
                          style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
                          {errMsg}
                        </div>
                      )}

                      {proposal.status === 'PENDING' && canEdit && (
                        <div className="pt-1 flex items-center gap-2 flex-wrap">
                          <input
                            value={reviewNotes[proposal.id] || ''}
                            onChange={e => setReviewNotes(prev => ({ ...prev, [proposal.id]: e.target.value }))}
                            placeholder="Optional review note..."
                            className="flex-1 min-w-[200px] px-2.5 py-1.5 rounded-lg border text-xs outline-none"
                            style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
                          />
                          <button
                            type="button"
                            disabled={isBusy}
                            onClick={() => void handleApprove(proposal, false)}
                            className="inline-flex items-center gap-1 px-3 py-1.5 rounded-lg text-xs font-medium text-white cursor-pointer disabled:opacity-50"
                            style={{ background: 'var(--color-primary)' }}
                          >
                            <Check size={13} /> Approve
                          </button>
                          <button
                            type="button"
                            disabled={isBusy}
                            onClick={() => void handleReject(proposal)}
                            className="inline-flex items-center gap-1 px-3 py-1.5 rounded-lg text-xs border cursor-pointer disabled:opacity-50"
                            style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
                          >
                            <X size={13} /> Reject
                          </button>
                        </div>
                      )}

                      {proposal.status !== 'PENDING' && (proposal.reviewed_by || proposal.review_note) && (
                        <div className="text-[11px] pt-1" style={{ color: 'var(--color-text-muted)' }}>
                          {proposal.status === 'APPROVED' ? 'Approved' : 'Rejected'} by {proposal.reviewed_by || 'editor'}
                          {proposal.reviewed_at ? ` · ${new Date(proposal.reviewed_at).toLocaleString()}` : ''}
                          {proposal.review_note ? ` — "${proposal.review_note}"` : ''}
                        </div>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </div>
      ) : staleDocs.length === 0 ? (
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
      )}
    </div>
  );
}

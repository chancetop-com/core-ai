import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { AlertTriangle, Check, ExternalLink, GitPullRequest, Loader2, X } from 'lucide-react';
import { ApiRequestError } from '../../../api/client';
import { knowledgeApi, type KnowledgeProposalView } from '../../../api/knowledge';

interface Props {
  kbId: string;
  proposalId: string;
}

export default function KnowledgeProposalCard({ kbId, proposalId }: Props) {
  const [proposal, setProposal] = useState<KnowledgeProposalView | null>(null);
  const [canEdit, setCanEdit] = useState(true);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState('');
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState('');
  const [actionError, setActionError] = useState('');
  const [shrinkWarning, setShrinkWarning] = useState('');

  useEffect(() => {
    let active = true;
    Promise.all([
      knowledgeApi.getProposal(kbId, proposalId),
      knowledgeApi.getBase(kbId).catch(() => null),
    ])
      .then(([data, base]) => {
        if (!active) return;
        setProposal(data);
        if (base?.my_role) {
          setCanEdit(base.my_role === 'OWNER' || base.my_role === 'ADMIN' || base.my_role === 'EDITOR');
        }
      })
      .catch(err => { if (active) setLoadError(err instanceof Error ? err.message : 'Unable to load proposal'); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [kbId, proposalId]);

  const handleApprove = async (confirmShrinkage = false) => {
    setBusy(true);
    setActionError('');
    try {
      const updated = await knowledgeApi.approveProposal(kbId, proposalId, {
        review_note: note.trim() || undefined,
        confirm_shrinkage: confirmShrinkage || undefined,
      });
      setProposal(updated);
      setShrinkWarning('');
    } catch (err) {
      if (err instanceof ApiRequestError && err.errorCode === 'SHRINKAGE_CONFIRMATION_REQUIRED') {
        setShrinkWarning(err.message);
      } else {
        setActionError(err instanceof Error ? err.message : 'Failed to approve proposal');
      }
    } finally {
      setBusy(false);
    }
  };

  const handleReject = async () => {
    setBusy(true);
    setActionError('');
    try {
      const updated = await knowledgeApi.rejectProposal(kbId, proposalId, {
        review_note: note.trim() || undefined,
      });
      setProposal(updated);
      setShrinkWarning('');
    } catch (err) {
      setActionError(err instanceof Error ? err.message : 'Failed to reject proposal');
    } finally {
      setBusy(false);
    }
  };

  if (loading) {
    return (
      <div className="rounded-xl border px-3.5 py-2.5 flex items-center gap-2 text-xs"
        style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text-secondary)' }}>
        <Loader2 size={13} className="animate-spin" /> Loading knowledge proposal...
      </div>
    );
  }

  if (loadError || !proposal) {
    return (
      <div className="rounded-xl border px-3.5 py-2.5 text-xs"
        style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)', color: 'var(--color-text-secondary)' }}>
        Knowledge proposal <code>{proposalId}</code> ({loadError || 'unavailable'})
      </div>
    );
  }

  const badgeStyle = proposal.status === 'APPROVED'
    ? { background: 'rgba(16,185,129,0.14)', color: '#10b981' }
    : proposal.status === 'REJECTED'
      ? { background: 'rgba(239,68,68,0.14)', color: '#ef4444' }
      : { background: 'var(--color-warning-bg)', color: 'var(--color-warning)' };

  const targetHref = proposal.target_document_id
    ? `/knowledge/${encodeURIComponent(kbId)}?doc=${encodeURIComponent(proposal.target_document_id)}`
    : `/knowledge/${encodeURIComponent(kbId)}?view=inbox`;

  return (
    <div className="rounded-xl border overflow-hidden text-xs"
      style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}>
      <div className="px-3.5 py-2.5 border-b flex items-center justify-between gap-2 flex-wrap"
        style={{ borderColor: 'var(--color-border)' }}>
        <div className="flex items-center gap-2 min-w-0 flex-wrap">
          <GitPullRequest size={14} style={{ color: 'var(--color-primary)' }} />
          <span className="font-semibold">Knowledge Proposal</span>
          <span className="px-1.5 py-0.5 rounded font-mono text-[10px]"
            style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
            {proposal.patch_mode}
          </span>
          <span className="font-mono truncate" style={{ color: 'var(--color-text)' }}>
            {proposal.target_path}{proposal.base_version != null ? `@v${proposal.base_version}` : ''}
          </span>
          <span className="px-2 py-0.5 rounded-full text-[10px] font-medium" style={badgeStyle}>
            {proposal.status}
          </span>
        </div>
        <Link
          to={targetHref}
          className="inline-flex items-center gap-1 text-[11px] hover:underline no-underline"
          style={{ color: 'var(--color-primary)' }}
        >
          Open <ExternalLink size={11} />
        </Link>
      </div>

      <div className="p-3.5 space-y-2.5">
        <div style={{ color: 'var(--color-text)' }}>{proposal.reason}</div>

        <div className="rounded-lg border overflow-hidden font-mono text-[11px]"
          style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
          {proposal.patch_mode === 'REPLACE_SECTION' && proposal.old_text && (
            <div className="p-2 border-b whitespace-pre-wrap break-words max-h-40 overflow-auto"
              style={{ borderColor: 'var(--color-border)', background: 'rgba(239,68,68,0.08)', color: 'var(--color-text)' }}>
              <div className="text-[10px] font-semibold uppercase mb-0.5" style={{ color: '#ef4444' }}>- Remove</div>
              {proposal.old_text}
            </div>
          )}
          <div className="p-2 whitespace-pre-wrap break-words max-h-48 overflow-auto"
            style={{ background: 'rgba(16,185,129,0.08)', color: 'var(--color-text)' }}>
            <div className="text-[10px] font-semibold uppercase mb-0.5" style={{ color: '#10b981' }}>
              {proposal.patch_mode === 'CREATE' ? `+ Create (${proposal.doc_type})` : proposal.patch_mode === 'APPEND' ? '+ Append' : '+ Replace With'}
            </div>
            {proposal.new_text}
          </div>
        </div>

        {shrinkWarning && (
          <div className="p-2.5 rounded-lg border space-y-2"
            style={{ borderColor: 'var(--color-warning)', background: 'var(--color-warning-bg)', color: 'var(--color-warning)' }}>
            <div className="flex items-start gap-1.5">
              <AlertTriangle size={13} className="shrink-0 mt-0.5" />
              <span>{shrinkWarning}</span>
            </div>
            <button
              type="button"
              disabled={busy}
              onClick={() => void handleApprove(true)}
              className="px-2.5 py-1 rounded-lg text-[11px] font-medium text-white cursor-pointer disabled:opacity-50"
              style={{ background: 'var(--color-warning)' }}
            >
              Confirm &amp; Approve (&gt;10% shrink)
            </button>
          </div>
        )}

        {actionError && (
          <div className="p-2 rounded-lg border"
            style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
            {actionError}
          </div>
        )}

        {proposal.status === 'PENDING' ? (
          canEdit ? (
            <div className="flex items-center gap-2 flex-wrap pt-0.5">
              <input
                value={note}
                onChange={e => setNote(e.target.value)}
                placeholder="Optional review note..."
                className="flex-1 min-w-[160px] px-2.5 py-1 rounded-lg border text-xs outline-none"
                style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
              />
              <button
                type="button"
                disabled={busy}
                onClick={() => void handleApprove(false)}
                className="inline-flex items-center gap-1 px-3 py-1 rounded-lg font-medium text-white cursor-pointer disabled:opacity-50"
                style={{ background: 'var(--color-primary)' }}
              >
                <Check size={12} /> Approve
              </button>
              <button
                type="button"
                disabled={busy}
                onClick={() => void handleReject()}
                className="inline-flex items-center gap-1 px-2.5 py-1 rounded-lg border cursor-pointer disabled:opacity-50"
                style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}
              >
                <X size={12} /> Reject
              </button>
            </div>
          ) : (
            <div className="text-[11px]" style={{ color: 'var(--color-text-muted)' }}>
              Awaiting editor approval in Knowledge Inbox.
            </div>
          )
        ) : (
          <div className="text-[11px]" style={{ color: 'var(--color-text-muted)' }}>
            {proposal.status === 'APPROVED' ? 'Approved and merged' : 'Rejected'}
            {proposal.reviewed_by ? ` by ${proposal.reviewed_by}` : ''}
            {proposal.review_note ? ` — "${proposal.review_note}"` : ''}
          </div>
        )}
      </div>
    </div>
  );
}

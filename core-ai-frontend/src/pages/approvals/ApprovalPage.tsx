import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import { AlertTriangle, ArrowLeft, CheckCircle2, Clock, ExternalLink, Shield, ShieldAlert, ShieldOff } from 'lucide-react';
import { approvalsApi, type ApprovalDecisionAction, type ToolApprovalView } from '../../api/approvals';
import { ApiRequestError } from '../../api/client';
import StatusBadge from '../../components/StatusBadge';
import { sanitizeReturnTo } from '../login/returnTo';

function extractTokenFromLocation(hash: string, search: string): { token: string | null; strippedFromUrl: boolean } {
  if (hash && hash.length > 1) {
    const hashParams = new URLSearchParams(hash.slice(1));
    const hashToken = hashParams.get('t');
    if (hashToken && hashToken.trim()) {
      return { token: hashToken.trim(), strippedFromUrl: true };
    }
  }
  if (search && search.length > 1) {
    const searchParams = new URLSearchParams(search.slice(1));
    const queryToken = searchParams.get('t');
    if (queryToken && queryToken.trim()) {
      return { token: queryToken.trim(), strippedFromUrl: true };
    }
  }
  return { token: null, strippedFromUrl: false };
}

function stripTokenFromBrowserUrl(pathname: string, search: string): void {
  const params = new URLSearchParams(search);
  params.delete('t');
  const nextSearch = params.toString();
  const cleanUrl = `${pathname}${nextSearch ? `?${nextSearch}` : ''}`;
  window.history.replaceState(null, '', cleanUrl);
}

function formatJson(raw: string): string {
  try {
    return JSON.stringify(JSON.parse(raw), null, 2);
  } catch {
    return raw;
  }
}

function hostLinkFor(approval: ToolApprovalView): { to: string; label: string } | null {
  if (approval.host_type === 'AGENT_RUN' && (approval.run_id || approval.host_id)) {
    const runId = approval.run_id || approval.host_id;
    return { to: `/runs/${encodeURIComponent(runId)}`, label: `View Agent Run (${runId})` };
  }
  if (approval.host_type === 'SESSION' && (approval.session_id || approval.host_id)) {
    const sessionId = approval.session_id || approval.host_id;
    return { to: `/chat?sessionId=${encodeURIComponent(sessionId)}`, label: `Open Chat Session (${sessionId})` };
  }
  return null;
}

export default function ApprovalPage() {
  const { approvalId } = useParams<{ approvalId: string }>();
  const location = useLocation();
  const navigate = useNavigate();

  const [approval, setApproval] = useState<ToolApprovalView | null>(null);
  const [loading, setLoading] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [reason, setReason] = useState('');
  const [notice, setNotice] = useState<string | null>(null);
  const [errorState, setErrorState] = useState<{ status?: number; message: string } | null>(null);
  const [decisionSuccess, setDecisionSuccess] = useState<string | null>(null);

  // Kept strictly in component memory — never written to localStorage/sessionStorage or rendered in DOM.
  const tokenRef = useRef<string | null>(null);

  const redirectToLogin = useCallback((tokenForReturn: string | null) => {
    const targetPath = `/approvals/${encodeURIComponent(approvalId ?? '')}${tokenForReturn ? `#t=${encodeURIComponent(tokenForReturn)}` : ''}`;
    const safeReturn = sanitizeReturnTo(targetPath);
    navigate(safeReturn ? `/login?returnTo=${encodeURIComponent(safeReturn)}` : '/login', { replace: true });
  }, [approvalId, navigate]);

  const loadApproval = useCallback(async (id: string, initialToken: string | null) => {
    setLoading(true);
    setErrorState(null);
    setNotice(null);
    try {
      const view = await approvalsApi.preview(id, initialToken ? { token: initialToken } : undefined);
      setApproval(view);
    } catch (err) {
      if (err instanceof ApiRequestError) {
        if (err.status === 401) {
          redirectToLogin(initialToken);
          return;
        }
        if (err.status === 410 && initialToken) {
          tokenRef.current = null;
          setNotice('This approval link has expired or was already used. Showing the pending request via your signed-in account.');
          try {
            const fallbackView = await approvalsApi.preview(id);
            setApproval(fallbackView);
            return;
          } catch (fallbackErr) {
            if (fallbackErr instanceof ApiRequestError && fallbackErr.status === 401) {
              redirectToLogin(null);
              return;
            }
            const fbStatus = fallbackErr instanceof ApiRequestError ? fallbackErr.status : undefined;
            setErrorState({
              status: fbStatus,
              message: fallbackErr instanceof Error ? fallbackErr.message : 'Failed to load approval request',
            });
            return;
          }
        }
        setErrorState({ status: err.status, message: err.message });
      } else {
        setErrorState({ message: err instanceof Error ? err.message : 'Failed to load approval request' });
      }
    } finally {
      setLoading(false);
    }
  }, [redirectToLogin]);

  useEffect(() => {
    if (!approvalId) return;
    const { token, strippedFromUrl } = extractTokenFromLocation(location.hash, location.search);
    tokenRef.current = token;
    if (strippedFromUrl) {
      stripTokenFromBrowserUrl(location.pathname, location.search);
    }
    void loadApproval(approvalId, token);
    // Only re-run when approvalId changes so stripping the URL hash does not re-trigger load.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [approvalId]);

  const handleDecision = async (action: ApprovalDecisionAction) => {
    if (!approvalId || !approval || submitting) return;
    setSubmitting(true);
    setErrorState(null);
    setDecisionSuccess(null);
    const activeToken = tokenRef.current;
    try {
      const res = await approvalsApi.decide(approvalId, {
        decision: action,
        reason: reason.trim() || undefined,
        token: activeToken || undefined,
        expected_args_sha256: approval.args_sha256,
      });
      tokenRef.current = null;
      setApproval(prev => prev ? {
        ...prev,
        status: res.status,
        execution_state: res.execution_state,
        decided_at: res.decided_at ?? prev.decided_at,
        decision_reason: reason.trim() || prev.decision_reason,
        decision_external_ref: res.decision_external_ref ?? prev.decision_external_ref,
        can_decide: false,
      } : prev);
      setDecisionSuccess(
        action === 'APPROVE'
          ? 'Approved. The agent has been triggered to execute the frozen tool call and resume.'
          : 'Rejected. The rejection has been recorded and returned to the agent.',
      );
    } catch (err) {
      if (err instanceof ApiRequestError) {
        if (err.status === 401) {
          redirectToLogin(activeToken);
          return;
        }
        if (err.status === 410 && activeToken) {
          tokenRef.current = null;
          setNotice('Your capability link expired before submission. Reloaded via your signed-in account — please submit again.');
          void loadApproval(approvalId, null);
          return;
        }
        if (err.status === 409) {
          setNotice(err.message || 'This approval request has already been decided or updated.');
          approvalsApi.get(approvalId).then(setApproval).catch(() => {});
          return;
        }
        setErrorState({ status: err.status, message: err.message });
      } else {
        setErrorState({ message: err instanceof Error ? err.message : 'Failed to submit decision' });
      }
    } finally {
      setSubmitting(false);
    }
  };

  if (loading) {
    return (
      <div className="p-6 max-w-3xl mx-auto text-sm" style={{ color: 'var(--color-text-secondary)' }}>
        Loading approval request...
      </div>
    );
  }

  if (!approval && errorState) {
    return (
      <div className="p-6 max-w-3xl mx-auto">
        <Link to="/approvals" className="inline-flex items-center gap-1 text-sm mb-4 hover:underline" style={{ color: 'var(--color-primary)' }}>
          <ArrowLeft size={15} /> Back to Pending Approvals
        </Link>
        <div className="rounded-xl border p-6 space-y-2" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
          <div className="flex items-center gap-2 text-base font-semibold" style={{ color: 'var(--color-error)' }}>
            <ShieldAlert size={18} />
            <span>
              {errorState.status === 403
                ? 'Access Denied — Not the Approver'
                : errorState.status === 404
                  ? 'Approval Request Not Found'
                  : 'Unable to Load Approval Request'}
            </span>
          </div>
          <p className="text-sm" style={{ color: 'var(--color-text-secondary)' }}>
            {errorState.status === 403
              ? 'Only the initiator / expected approver who triggered this run or session can view and approve this tool call.'
              : errorState.message}
          </p>
        </div>
      </div>
    );
  }

  if (!approval) return null;

  const isPending = approval.status === 'PENDING';
  const canDecide = isPending && approval.can_decide !== false;
  const hostLink = hostLinkFor(approval);
  const safeGuideUrl = approval.business_guide_url && approval.business_guide_url.startsWith('https://')
    ? approval.business_guide_url
    : null;

  return (
    <div className="p-6 max-w-3xl mx-auto space-y-5">
      <div className="flex items-center justify-between">
        <Link to="/approvals" className="inline-flex items-center gap-1 text-sm hover:underline" style={{ color: 'var(--color-primary)' }}>
          <ArrowLeft size={15} /> Back to Pending Approvals
        </Link>
        <span className="text-xs font-mono" style={{ color: 'var(--color-text-secondary)' }}>{approval.approval_id}</span>
      </div>

      {notice && (
        <div className="rounded-lg border px-4 py-3 text-sm flex items-start gap-2"
          style={{ borderColor: 'rgba(245,158,11,0.45)', background: 'rgba(245,158,11,0.08)', color: '#d97706' }}>
          <AlertTriangle size={16} className="mt-0.5 shrink-0" />
          <span>{notice}</span>
        </div>
      )}

      {errorState && (
        <div className="rounded-lg border px-4 py-3 text-sm"
          style={{ borderColor: 'rgba(239,68,68,0.45)', background: 'rgba(239,68,68,0.08)', color: 'var(--color-error)' }}>
          {errorState.status === 403 ? 'Permission denied: you are not allowed to decide this approval.' : errorState.message}
        </div>
      )}

      {decisionSuccess && (
        <div className="rounded-lg border px-4 py-3 text-sm flex items-start gap-2"
          style={{ borderColor: 'rgba(34,197,94,0.45)', background: 'rgba(34,197,94,0.08)', color: '#16a34a' }}>
          <CheckCircle2 size={16} className="mt-0.5 shrink-0" />
          <div className="space-y-1">
            <div>{decisionSuccess}</div>
            {hostLink && (
              <Link to={hostLink.to} className="inline-flex items-center gap-1 text-xs font-medium underline" style={{ color: 'var(--color-primary)' }}>
                {hostLink.label}
              </Link>
            )}
          </div>
        </div>
      )}

      <div className="rounded-xl border p-5 space-y-4" style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)' }}>
        <div className="flex items-start justify-between gap-4 flex-wrap">
          <div>
            <h1 className="text-lg font-semibold flex items-center gap-2">
              <Shield size={18} style={{ color: '#f59e0b' }} />
              <span>Tool Call Approval</span>
            </h1>
            <div className="mt-1 text-sm font-mono font-medium">{approval.tool_name}</div>
          </div>
          <div className="flex items-center gap-2">
            <StatusBadge status={approval.status} />
            <span className="px-2 py-0.5 rounded text-xs font-mono"
              style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
              {approval.execution_state}
            </span>
          </div>
        </div>

        <dl className="grid grid-cols-1 sm:grid-cols-2 gap-3 text-xs border-t pt-4" style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
          <div>
            <dt className="mb-0.5">Source / Namespace</dt>
            <dd className="font-mono" style={{ color: 'var(--color-text)' }}>
              {approval.tool_source_type}
              {approval.tool_namespace ? ` · ${approval.tool_namespace}` : ''}
              {approval.tool_display_source ? ` (${approval.tool_display_source})` : ''}
            </dd>
          </div>
          <div>
            <dt className="mb-0.5">Host</dt>
            <dd className="font-mono" style={{ color: 'var(--color-text)' }}>
              {hostLink ? (
                <Link to={hostLink.to} className="hover:underline" style={{ color: 'var(--color-primary)' }}>
                  {approval.host_type} · {approval.host_id}
                </Link>
              ) : (
                `${approval.host_type} · ${approval.host_id}`
              )}
            </dd>
          </div>
          {approval.agent_id && (
            <div>
              <dt className="mb-0.5">Agent</dt>
              <dd className="font-mono" style={{ color: 'var(--color-text)' }}>
                <Link to={`/agents/${encodeURIComponent(approval.agent_id)}`} className="hover:underline" style={{ color: 'var(--color-primary)' }}>
                  {approval.agent_id}
                </Link>
              </dd>
            </div>
          )}
          <div>
            <dt className="mb-0.5">Initiator / Expected Approver</dt>
            <dd className="font-mono" style={{ color: 'var(--color-text)' }}>
              {approval.initiator_user_id}
              {approval.expected_approver_id !== approval.initiator_user_id ? ` → ${approval.expected_approver_id}` : ''}
            </dd>
          </div>
          <div>
            <dt className="mb-0.5">Created At</dt>
            <dd style={{ color: 'var(--color-text)' }}>{new Date(approval.created_at).toLocaleString()}</dd>
          </div>
          <div>
            <dt className="mb-0.5">Wait Expiration</dt>
            <dd className="inline-flex items-center gap-1" style={{ color: 'var(--color-text)' }}>
              <Clock size={12} />
              {approval.wait_expires_at ? new Date(approval.wait_expires_at).toLocaleString() : 'No automatic expiration'}
            </dd>
          </div>
        </dl>

        {safeGuideUrl && (
          <div className="text-xs border-t pt-3" style={{ borderColor: 'var(--color-border)' }}>
            <a href={safeGuideUrl} target="_blank" rel="noopener noreferrer"
              className="inline-flex items-center gap-1 hover:underline" style={{ color: 'var(--color-primary)' }}>
              <ExternalLink size={13} /> Approval guide / documentation
            </a>
          </div>
        )}

        {approval.sandbox_ephemeral_notice && (
          <div className="rounded-lg border px-3 py-2 text-xs"
            style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-tertiary)', color: 'var(--color-text-secondary)' }}>
            {approval.sandbox_ephemeral_notice}
          </div>
        )}

        <div className="border-t pt-4 space-y-2" style={{ borderColor: 'var(--color-border)' }}>
          <div className="flex items-center justify-between gap-2 flex-wrap">
            <h2 className="text-xs font-semibold uppercase tracking-wide" style={{ color: 'var(--color-text-secondary)' }}>
              Frozen Arguments
            </h2>
            <span className="text-[11px] font-mono" style={{ color: 'var(--color-text-secondary)' }}>
              SHA-256: {approval.args_sha256}
            </span>
          </div>
          <pre className="text-xs whitespace-pre-wrap p-3 rounded-lg overflow-auto max-h-72 font-mono"
            style={{ background: 'var(--color-bg-tertiary)', color: 'var(--color-text)' }}>
            {formatJson(approval.canonical_args_json)}
          </pre>
          <p className="text-xs" style={{ color: 'var(--color-text-secondary)' }}>
            Approving will execute this tool call exactly once with the frozen arguments shown above.
          </p>
        </div>

        {isPending && !canDecide && (
          <div className="rounded-lg border px-3.5 py-2.5 text-xs"
            style={{ borderColor: 'rgba(245,158,11,0.35)', background: 'rgba(245,158,11,0.06)', color: 'var(--color-text-secondary)' }}>
            Read-only access: only the expected approver ({approval.expected_approver_id}) can approve or reject this request.
          </div>
        )}

        {canDecide && (
          <div className="border-t pt-4 space-y-3" style={{ borderColor: 'var(--color-border)' }}>
            <label className="block text-xs">
              <span className="block mb-1" style={{ color: 'var(--color-text-secondary)' }}>Reason (optional)</span>
              <input
                type="text"
                aria-label="Decision reason"
                value={reason}
                onChange={e => setReason(e.target.value)}
                placeholder="Optional note recorded in the approval audit log"
                className="w-full px-3 py-2 rounded-lg border text-sm"
                style={{ background: 'var(--color-bg-tertiary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
              />
            </label>
            <div className="flex items-center gap-3">
              <button
                type="button"
                disabled={submitting}
                onClick={() => void handleDecision('APPROVE')}
                className="inline-flex items-center gap-1.5 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-50"
                style={{ background: 'var(--color-success)' }}
              >
                <Shield size={15} /> {submitting ? 'Submitting...' : 'Approve'}
              </button>
              <button
                type="button"
                disabled={submitting}
                onClick={() => void handleDecision('REJECT')}
                className="inline-flex items-center gap-1.5 px-4 py-2 rounded-lg text-sm font-medium text-white cursor-pointer disabled:opacity-50"
                style={{ background: 'var(--color-error)' }}
              >
                <ShieldOff size={15} /> Reject
              </button>
            </div>
          </div>
        )}

        {!isPending && (
          <div className="border-t pt-4 text-xs space-y-1" style={{ borderColor: 'var(--color-border)', color: 'var(--color-text-secondary)' }}>
            <div>
              Decision: <strong style={{ color: 'var(--color-text)' }}>{approval.status}</strong>
              {approval.decided_by ? ` by ${approval.decided_by}` : ''}
              {approval.decided_channel ? ` via ${approval.decided_channel}` : ''}
            </div>
            {approval.decided_at && <div>Decided At: {new Date(approval.decided_at).toLocaleString()}</div>}
            {approval.decision_reason && <div>Reason: {approval.decision_reason}</div>}
            {approval.decision_external_ref && <div>External Ref: {approval.decision_external_ref}</div>}
            {hostLink && (
              <div className="pt-1">
                <Link to={hostLink.to} className="hover:underline font-medium" style={{ color: 'var(--color-primary)' }}>
                  {hostLink.label}
                </Link>
              </div>
            )}
          </div>
        )}
      </div>
    </div>
  );
}

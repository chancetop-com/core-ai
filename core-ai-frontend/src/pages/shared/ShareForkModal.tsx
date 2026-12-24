import { useEffect, useRef, useState } from 'react';
import { GitBranch, Loader2, LogIn, X } from 'lucide-react';
import { ShareRequestError, sessionShareForkApi } from '../../api/sessionShares';
import type { ForkSharedSessionRequest, ForkSharedSessionResponse, ShareForkPreview } from '../../api/sessionShares';

interface Props {
  token: string;
  sourceTitle?: string;
  upToMessageSeq?: number;
  onForked: (result: ForkSharedSessionResponse) => void;
  onClose: () => void;
}

type Mode = 'source' | 'detach' | 'switch';

export default function ShareForkModal({ token, sourceTitle, upToMessageSeq, onForked, onClose }: Props) {
  const [loading, setLoading] = useState(true);
  const [authRequired, setAuthRequired] = useState(false);
  const [preview, setPreview] = useState<ShareForkPreview | null>(null);
  const [agents, setAgents] = useState<{ id: string; name: string }[]>([]);
  const [mode, setMode] = useState<Mode>('detach');
  const [targetAgentId, setTargetAgentId] = useState('');
  const [title, setTitle] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState('');
  const lastSubmissionRef = useRef<{ fingerprint: string; key: string } | null>(null);

  useEffect(() => {
    let cancelled = false;
    sessionShareForkApi.preview(token)
      .then(async info => {
        if (cancelled) return;
        setPreview(info);
        if (info.forkable) {
          if (info.source_agent_accessible && info.source_agent_id) {
            setMode('source');
          } else {
            setMode('detach');
          }
          const list = await sessionShareForkApi.listAgents();
          if (cancelled) return;
          setAgents(list);
          if (list.length > 0) setTargetAgentId(list[0].id);
        }
      })
      .catch(reason => {
        if (cancelled) return;
        if (reason instanceof ShareRequestError && (reason.status === 401 || reason.status === 403)) {
          setAuthRequired(true);
          return;
        }
        setError(reason instanceof Error ? reason.message : 'Unable to check fork eligibility.');
      })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [token]);

  useEffect(() => {
    const handler = (event: KeyboardEvent) => { if (event.key === 'Escape' && !submitting) onClose(); };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, [onClose, submitting]);

  const handleSubmit = async () => {
    if (submitting || !preview?.forkable) return;
    if (mode === 'switch' && !targetAgentId) {
      setError('Select one of your agents or continue in pure conversation mode.');
      return;
    }
    setSubmitting(true);
    setError('');
    try {
      const payload: ForkSharedSessionRequest = {};
      if (upToMessageSeq != null) payload.up_to_message_seq = upToMessageSeq;
      if (title.trim()) payload.title = title.trim();
      if (mode === 'detach') payload.detach_agent = true;
      if (mode === 'switch') payload.target_agent_id = targetAgentId;
      const fingerprint = JSON.stringify(payload);
      if (!lastSubmissionRef.current || lastSubmissionRef.current.fingerprint !== fingerprint) {
        const key = typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
          ? crypto.randomUUID()
          : `share-fork-${Date.now()}-${Math.random().toString(36).slice(2)}`;
        lastSubmissionRef.current = { fingerprint, key };
      }
      const result = await sessionShareForkApi.fork(token, payload, lastSubmissionRef.current.key);
      onForked(result);
    } catch (reason) {
      if (reason instanceof ShareRequestError && reason.errorCode === 'FORK_AGENT_SELECTION_REQUIRED') {
        setPreview(prev => prev ? { ...prev, source_agent_accessible: false, source_agent_id: null, source_agent_name: null } : prev);
        setMode('detach');
        setError('You do not have access to the original agent. Choose pure conversation mode or pick one of your own agents.');
      } else if (reason instanceof ShareRequestError && reason.status === 401) {
        setAuthRequired(true);
      } else {
        setError(reason instanceof Error ? reason.message : 'Failed to fork shared conversation.');
      }
      setSubmitting(false);
    }
  };

  const canUseSourceAgent = Boolean(preview?.source_agent_accessible && preview?.source_agent_id);

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4" style={{ background: 'rgba(0,0,0,0.45)' }}
      onClick={() => !submitting && onClose()}>
      <section role="dialog" aria-modal="true" aria-label="Fork shared conversation" onClick={e => e.stopPropagation()}
        className="w-full max-w-md rounded-xl border p-5 shadow-xl"
        style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}>
        <div className="flex items-center justify-between mb-3">
          <div className="flex items-center gap-2 text-sm font-semibold">
            <GitBranch size={16} style={{ color: 'var(--color-primary)' }} />
            <span>{upToMessageSeq != null ? `Fork from message #${upToMessageSeq}` : 'Fork shared conversation'}</span>
          </div>
          <button type="button" onClick={onClose} disabled={submitting} aria-label="Close" className="p-1 cursor-pointer">
            <X size={15} />
          </button>
        </div>

        {loading ? (
          <div className="py-6 flex justify-center gap-2 text-xs" style={{ color: 'var(--color-text-secondary)' }}>
            <Loader2 size={16} className="animate-spin" /> Checking fork access…
          </div>
        ) : authRequired ? (
          <div className="space-y-3 text-xs">
            <p style={{ color: 'var(--color-text-secondary)' }}>
              Sign in with your account to fork this shared conversation into your own workspace.
            </p>
            <div className="flex justify-end gap-2">
              <button type="button" onClick={onClose} className="px-3 py-1.5 rounded-lg cursor-pointer"
                style={{ color: 'var(--color-text-secondary)' }}>Cancel</button>
              <a href={`/login?returnTo=${encodeURIComponent(window.location.pathname)}`}
                onClick={() => {
                  try {
                    localStorage.removeItem('apiKey');
                    localStorage.removeItem('user');
                  } catch { /* ignore storage errors */ }
                }}
                className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-lg font-medium no-underline"
                style={{ background: 'var(--color-primary)', color: 'white' }}>
                <LogIn size={13} /> Sign in
              </a>
            </div>
          </div>
        ) : !preview?.forkable ? (
          <div className="space-y-3 text-xs">
            <p role="alert" style={{ color: 'var(--color-error)' }}>
              {error || 'Forking is not enabled for this share link.'}
            </p>
            <div className="flex justify-end">
              <button type="button" onClick={onClose} className="px-3 py-1.5 rounded-lg cursor-pointer">Close</button>
            </div>
          </div>
        ) : (
          <>
            <p className="text-xs mb-3" style={{ color: 'var(--color-text-secondary)' }}>
              Imports public conversation text and eligible attachments into a new independent session in your account
              {preview.estimated_tokens ? ` (~${preview.estimated_tokens.toLocaleString()} tokens)` : ''}.
            </p>

            {!preview.source_agent_accessible && (
              <div className="mb-3 rounded-lg p-2.5 text-xs" style={{ background: 'var(--color-bg-secondary)', color: 'var(--color-text-secondary)' }}>
                You do not have access to the original agent. Continue in pure conversation mode or pick one of your own agents.
              </div>
            )}

            <div className="mb-3">
              <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
                Title (optional)
              </label>
              <input type="text" maxLength={100} value={title} onChange={e => setTitle(e.target.value)}
                placeholder={`Fork of ${sourceTitle || 'Shared conversation'}`} disabled={submitting}
                className="w-full rounded-lg border px-3 py-1.5 text-sm outline-none"
                style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }} />
            </div>

            <div className="mb-4">
              <div className="text-xs font-medium mb-2" style={{ color: 'var(--color-text-secondary)' }}>Continue with</div>
              <div className="flex flex-col gap-2 text-xs">
                {canUseSourceAgent && (
                  <label className="flex items-center gap-2 cursor-pointer">
                    <input type="radio" name="share-fork-mode" checked={mode === 'source'}
                      onChange={() => setMode('source')} disabled={submitting} />
                    <span>Original agent ({preview.source_agent_name || preview.source_agent_id})</span>
                  </label>
                )}
                <label className="flex items-center gap-2 cursor-pointer">
                  <input type="radio" name="share-fork-mode" checked={mode === 'detach'}
                    onChange={() => setMode('detach')} disabled={submitting} />
                  <span>Pure conversation (no tools, no sandbox)</span>
                </label>
                {agents.length > 0 && (
                  <label className="flex items-center gap-2 cursor-pointer">
                    <input type="radio" name="share-fork-mode" checked={mode === 'switch'}
                      onChange={() => setMode('switch')} disabled={submitting} />
                    <span>Use one of my agents</span>
                  </label>
                )}
              </div>
              {mode === 'switch' && agents.length > 0 && (
                <select aria-label="Target agent" value={targetAgentId} onChange={e => setTargetAgentId(e.target.value)}
                  disabled={submitting} className="mt-2 w-full rounded-lg border px-2.5 py-1.5 text-xs outline-none"
                  style={{ background: 'var(--color-bg-secondary)', borderColor: 'var(--color-border)', color: 'var(--color-text)' }}>
                  {agents.map(agent => <option key={agent.id} value={agent.id}>{agent.name}</option>)}
                </select>
              )}
            </div>

            {error && (
              <p role="alert" className="mb-3 text-xs" style={{ color: 'var(--color-error)' }}>{error}</p>
            )}

            <div className="flex justify-end gap-2">
              <button type="button" onClick={onClose} disabled={submitting} className="px-3 py-1.5 rounded-lg text-xs cursor-pointer"
                style={{ color: 'var(--color-text-secondary)' }}>Cancel</button>
              <button type="button" onClick={() => void handleSubmit()} disabled={submitting}
                className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-lg text-xs font-medium cursor-pointer disabled:opacity-50"
                style={{ background: 'var(--color-primary)', color: 'white' }}>
                {submitting ? <Loader2 size={13} className="animate-spin" /> : <GitBranch size={13} />}
                {submitting ? 'Forking…' : 'Fork & Continue'}
              </button>
            </div>
          </>
        )}
      </section>
    </div>
  );
}

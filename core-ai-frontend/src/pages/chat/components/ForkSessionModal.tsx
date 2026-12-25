import { useRef, useState } from 'react';
import { Code2, GitBranch, Loader2, X } from 'lucide-react';
import type { ForkSessionRequest } from '../../../api/session';
import ApiCodeBlock from '../../../components/ApiCodeBlock';
import { maskApiKey, readStoredApiKey } from '../../../components/apiKeyDisplay';

export interface ForkAgentOption {
  id: string;
  name: string;
}

interface Props {
  sessionId?: string;
  sourceTitle?: string;
  currentAgentId?: string;
  upToMessageSeq?: number;
  agents: ForkAgentOption[];
  onConfirm: (request: ForkSessionRequest, idempotencyKey: string) => Promise<void>;
  onClose: () => void;
}

type TakeoverMode = 'same' | 'detach' | 'switch';

function buildLiveForkCurl(opts: {
  sessionId: string;
  upToMessageSeq?: number;
  title: string;
  mode: TakeoverMode;
  targetAgentId: string;
  includeAsyncPrompt: boolean;
  apiKey: string;
}): string {
  const body: Record<string, unknown> = {};
  if (opts.upToMessageSeq != null) body.up_to_message_seq = opts.upToMessageSeq;
  if (opts.title.trim()) body.title = opts.title.trim();
  if (opts.mode === 'detach') body.detach_agent = true;
  if (opts.mode === 'switch' && opts.targetAgentId) body.target_agent_id = opts.targetAgentId;
  if (opts.includeAsyncPrompt) body.prompt = 'Summarize the key takeaways in 3 bullet points';

  const bodyJson = JSON.stringify(body, null, 2)
    .split('\n')
    .map((line, index) => (index === 0 ? line : `  ${line}`))
    .join('\n');
  const origin = window.location.origin;
  const escapedBody = bodyJson.replaceAll("'", "'\\''");
  return `curl -X POST '${origin}/api/sessions/${opts.sessionId}/fork' \\
  -H 'Content-Type: application/json' \\
  -H 'Authorization: Bearer ${opts.apiKey}' \\
  -H 'Idempotency-Key: fork-${opts.sessionId.slice(0, 8)}-1' \\
  -d '${escapedBody}'`;
}

export default function ForkSessionModal({
  sessionId,
  sourceTitle,
  currentAgentId,
  upToMessageSeq,
  agents,
  onConfirm,
  onClose,
}: Props) {
  const [mode, setMode] = useState<TakeoverMode>('same');
  const [targetAgentId, setTargetAgentId] = useState<string>(() => {
    const alternative = agents.find(a => a.id !== currentAgentId);
    return alternative?.id || agents[0]?.id || '';
  });
  const [title, setTitle] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState('');
  const [showApi, setShowApi] = useState(false);
  const [includeAsyncPrompt, setIncludeAsyncPrompt] = useState(false);
  const lastSubmissionRef = useRef<{ fingerprint: string; key: string } | null>(null);

  const storedKey = readStoredApiKey() || '';
  const rawApiKey = storedKey || '<YOUR_API_KEY>';
  const liveCurl = sessionId
    ? buildLiveForkCurl({
        sessionId,
        upToMessageSeq,
        title,
        mode,
        targetAgentId,
        includeAsyncPrompt,
        apiKey: rawApiKey,
      })
    : '';
  const displayCurl = storedKey ? liveCurl.split(rawApiKey).join(maskApiKey(storedKey)) : liveCurl;

  const handleSubmit = async () => {
    if (submitting) return;
    if (mode === 'switch' && !targetAgentId) {
      setError('Select an agent to take over the forked session.');
      return;
    }
    setSubmitting(true);
    setError('');
    try {
      const payload: ForkSessionRequest = { source: 'chat' };
      if (upToMessageSeq != null) payload.up_to_message_seq = upToMessageSeq;
      if (title.trim()) payload.title = title.trim();
      if (mode === 'detach') payload.detach_agent = true;
      if (mode === 'switch') payload.target_agent_id = targetAgentId;
      const fingerprint = JSON.stringify(payload);
      if (!lastSubmissionRef.current || lastSubmissionRef.current.fingerprint !== fingerprint) {
        const key = typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
          ? crypto.randomUUID()
          : `fork-${Date.now()}-${Math.random().toString(36).slice(2)}`;
        lastSubmissionRef.current = { fingerprint, key };
      }
      await onConfirm(payload, lastSubmissionRef.current.key);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to fork conversation');
      setSubmitting(false);
    }
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center p-4"
      style={{ background: 'rgba(0,0,0,0.45)' }}
      onClick={() => !submitting && onClose()}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Fork conversation"
        onClick={e => e.stopPropagation()}
        className={`w-full ${showApi ? 'max-w-xl' : 'max-w-md'} rounded-xl border p-5 shadow-xl transition-all`}
        style={{ background: 'var(--color-bg)', borderColor: 'var(--color-border)' }}
      >
        <div className="flex items-center justify-between mb-3">
          <div className="flex items-center gap-2 text-sm font-semibold" style={{ color: 'var(--color-text)' }}>
            <GitBranch size={16} style={{ color: 'var(--color-primary)' }} />
            <span>{upToMessageSeq != null ? 'Fork from this message' : 'Fork conversation'}</span>
          </div>
          <button
            type="button"
            onClick={onClose}
            disabled={submitting}
            className="p-1 rounded cursor-pointer hover:opacity-80"
            style={{ color: 'var(--color-text-secondary)' }}
            aria-label="Close"
          >
            <X size={15} />
          </button>
        </div>

        <p className="text-xs mb-4" style={{ color: 'var(--color-text-secondary)' }}>
          Create an independent branch with history up to {upToMessageSeq != null ? `message #${upToMessageSeq}` : 'the latest completed reply'}.
        </p>

        <div className="mb-3">
          <label className="block text-xs font-medium mb-1" style={{ color: 'var(--color-text-secondary)' }}>
            Title (optional)
          </label>
          <input
            type="text"
            maxLength={100}
            value={title}
            onChange={e => setTitle(e.target.value)}
            placeholder={`Fork of ${sourceTitle || 'Untitled'}`}
            disabled={submitting}
            className="w-full rounded-lg border px-3 py-1.5 text-sm outline-none"
            style={{
              background: 'var(--color-bg-secondary)',
              borderColor: 'var(--color-border)',
              color: 'var(--color-text)',
            }}
          />
        </div>

        <div className="mb-4">
          <div className="text-xs font-medium mb-2" style={{ color: 'var(--color-text-secondary)' }}>
            Agent &amp; tools
          </div>
          <div className="flex flex-col gap-2 text-xs">
            <label className="flex items-center gap-2 cursor-pointer" style={{ color: 'var(--color-text)' }}>
              <input
                type="radio"
                name="fork-mode"
                checked={mode === 'same'}
                onChange={() => setMode('same')}
                disabled={submitting}
              />
              <span>Keep current {currentAgentId ? 'agent & tools' : 'chat mode'}</span>
            </label>
            <label className="flex items-center gap-2 cursor-pointer" style={{ color: 'var(--color-text)' }}>
              <input
                type="radio"
                name="fork-mode"
                checked={mode === 'detach'}
                onChange={() => setMode('detach')}
                disabled={submitting}
              />
              <span>Detach to pure chat (no tools, no sandbox)</span>
            </label>
            {agents.length > 0 && (
              <label className="flex items-center gap-2 cursor-pointer" style={{ color: 'var(--color-text)' }}>
                <input
                  type="radio"
                  name="fork-mode"
                  checked={mode === 'switch'}
                  onChange={() => setMode('switch')}
                  disabled={submitting}
                />
                <span>Switch to another agent</span>
              </label>
            )}
          </div>
          {mode === 'switch' && agents.length > 0 && (
            <select
              value={targetAgentId}
              onChange={e => setTargetAgentId(e.target.value)}
              disabled={submitting}
              className="mt-2 w-full rounded-lg border px-2.5 py-1.5 text-xs outline-none"
              style={{
                background: 'var(--color-bg-secondary)',
                borderColor: 'var(--color-border)',
                color: 'var(--color-text)',
              }}
            >
              {agents.map(agent => (
                <option key={agent.id} value={agent.id}>{agent.name}</option>
              ))}
            </select>
          )}
        </div>

        {error && (
          <div className="mb-3 rounded-lg px-3 py-2 text-xs"
            style={{ background: 'var(--color-danger, #e5484d)' + '18', color: 'var(--color-danger, #e5484d)' }}>
            {error}
          </div>
        )}

        {showApi && sessionId && (
          <div className="mb-4 space-y-2">
            <div className="flex items-center justify-between gap-2">
              <span className="text-[11px] font-medium" style={{ color: 'var(--color-text-secondary)' }}>
                Equivalent Fork API request
              </span>
              <label className="inline-flex items-center gap-1.5 text-[11px] cursor-pointer" style={{ color: 'var(--color-text-secondary)' }}>
                <input
                  type="checkbox"
                  checked={includeAsyncPrompt}
                  onChange={e => setIncludeAsyncPrompt(e.target.checked)}
                />
                <span>Include async prompt</span>
              </label>
            </div>
            <ApiCodeBlock
              method="POST"
              endpoint={`/api/sessions/${sessionId}/fork`}
              code={liveCurl}
              displayCode={displayCurl}
              compact
            />
          </div>
        )}

        <div className="flex items-center justify-between gap-2">
          <div>
            {sessionId && (
              <button
                type="button"
                onClick={() => setShowApi(prev => !prev)}
                disabled={submitting}
                className="inline-flex items-center gap-1.5 px-2.5 py-1.5 rounded-lg text-xs font-medium cursor-pointer transition-colors"
                style={{
                  background: showApi ? 'var(--color-primary-bg)' : 'var(--color-bg-tertiary)',
                  color: showApi ? 'var(--color-primary)' : 'var(--color-text-secondary)',
                }}
              >
                <Code2 size={13} />
                <span>{showApi ? 'Hide API' : 'API cURL'}</span>
              </button>
            )}
          </div>
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={onClose}
              disabled={submitting}
              className="px-3 py-1.5 rounded-lg text-xs cursor-pointer"
              style={{ color: 'var(--color-text-secondary)' }}
            >
              Cancel
            </button>
            <button
              type="button"
              onClick={() => void handleSubmit()}
              disabled={submitting}
              className="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-lg text-xs font-medium cursor-pointer disabled:opacity-50"
              style={{ background: 'var(--color-primary)', color: 'white' }}
            >
              {submitting ? <Loader2 size={13} className="animate-spin" /> : <GitBranch size={13} />}
              {submitting ? 'Forking…' : 'Create fork'}
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}

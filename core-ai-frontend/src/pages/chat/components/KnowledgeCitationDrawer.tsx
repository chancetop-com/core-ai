import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { BookOpen, Check, Clock, ExternalLink, Link2, Loader2, X } from 'lucide-react';
import { knowledgeApi, type ReadKnowledgeResponse } from '../../../api/knowledge';
import type { KnowledgeCitationRef } from './knowledgeCitations';

interface Props {
  citation: KnowledgeCitationRef;
  onClose: () => void;
  onNavigateCitation?: (next: KnowledgeCitationRef) => void;
}

export default function KnowledgeCitationDrawer({ citation, onClose, onNavigateCitation }: Props) {
  const navigate = useNavigate();
  const [data, setData] = useState<ReadKnowledgeResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [verifying, setVerifying] = useState(false);
  const [verified, setVerified] = useState(false);

  const windowStart = citation.startLine ? Math.max(1, citation.startLine - 6) : 1;
  const windowLines = citation.startLine && citation.endLine
    ? Math.max(40, citation.endLine - citation.startLine + 20)
    : 120;

  useEffect(() => {
    let active = true;
    setLoading(true);
    setError('');
    setVerified(false);
    knowledgeApi.read(citation.kbId, {
      docId: citation.docId,
      version: citation.version,
      startLine: windowStart,
      maxLines: windowLines,
    })
      .then(res => {
        if (active) setData(res);
      })
      .catch(err => {
        if (active) setError(err instanceof Error ? err.message : 'Failed to load cited document');
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => { active = false; };
  }, [citation.kbId, citation.docId, citation.version, windowStart, windowLines]);

  const handleVerify = async () => {
    setVerifying(true);
    try {
      await knowledgeApi.verifyDocument(citation.kbId, citation.docId);
      setVerified(true);
      setData(prev => prev ? { ...prev, stale: false } : prev);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to verify document');
    } finally {
      setVerifying(false);
    }
  };

  const lines = data?.content ? data.content.split('\n') : [];

  return (
    <aside
      data-testid="knowledge-citation-drawer"
      className="w-[380px] max-w-[90vw] shrink-0 border-l flex flex-col overflow-hidden"
      style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg-secondary)' }}
    >
      <div className="h-12 px-4 border-b flex items-center justify-between gap-2 shrink-0" style={{ borderColor: 'var(--color-border)' }}>
        <div className="flex items-center gap-2 min-w-0">
          <BookOpen size={15} className="shrink-0" style={{ color: 'var(--color-primary)' }} />
          <span className="text-xs font-semibold truncate">Cited Knowledge</span>
        </div>
        <button
          type="button"
          onClick={onClose}
          className="p-1 rounded-lg cursor-pointer hover:opacity-80"
          style={{ color: 'var(--color-text-secondary)' }}
          aria-label="Close citation drawer"
        >
          <X size={16} />
        </button>
      </div>

      <div className="flex-1 overflow-y-auto p-4 space-y-3 text-xs">
        {loading && (
          <div className="py-12 flex items-center justify-center gap-2" style={{ color: 'var(--color-text-secondary)' }}>
            <Loader2 size={15} className="animate-spin" /> Loading source lines...
          </div>
        )}

        {error && (
          <div className="p-3 rounded-xl border" style={{ borderColor: 'var(--color-error)', background: 'var(--color-error-bg)', color: 'var(--color-error)' }}>
            {error}
          </div>
        )}

        {!loading && data && (
          <>
            <div className="space-y-1">
              <div className="text-sm font-semibold">{data.title}</div>
              <div className="font-mono text-[11px] break-all" style={{ color: 'var(--color-text-secondary)' }}>
                {data.path} · v{data.doc_version}
                {data.doc_version !== data.current_version ? ` (current v${data.current_version})` : ''}
                {citation.startLine ? ` · #L${citation.startLine}${citation.endLine && citation.endLine !== citation.startLine ? `-L${citation.endLine}` : ''}` : ''}
              </div>
            </div>

            {data.stale && (
              <div className="p-2.5 rounded-lg border flex items-center justify-between gap-2"
                style={{ borderColor: 'var(--color-warning)', background: 'var(--color-warning-bg)' }}>
                <span className="flex items-center gap-1.5">
                  <Clock size={13} style={{ color: 'var(--color-warning)' }} />
                  Past verification ({data.stale_after})
                </span>
                <button
                  type="button"
                  disabled={verifying}
                  onClick={handleVerify}
                  className="px-2 py-1 rounded font-medium cursor-pointer"
                  style={{ background: 'var(--color-warning)', color: 'var(--color-on-warning)' }}
                >
                  {verifying ? 'Verifying...' : 'Confirm Valid'}
                </button>
              </div>
            )}

            {verified && (
              <div className="p-2 rounded-lg flex items-center gap-1.5"
                style={{ background: 'var(--color-success-bg)', color: 'var(--color-success)' }}>
                <Check size={13} /> Verified valid
              </div>
            )}

            {data.untrusted && (
              <div className="p-2 rounded-lg border flex items-center justify-between gap-2"
                style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
                <span className="flex items-center gap-1.5" style={{ color: 'var(--color-text-secondary)' }}>
                  <Link2 size={12} /> Synced EXTERNAL mirror
                </span>
                {data.source_url && (
                  <a href={data.source_url} target="_blank" rel="noopener noreferrer" className="underline" style={{ color: 'var(--color-primary)' }}>
                    Source ↗
                  </a>
                )}
              </div>
            )}

            <div className="rounded-xl border overflow-x-auto font-mono text-[11.5px] leading-5 py-2"
              style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}>
              {lines.map((line, idx) => {
                const lineNo = data.start_line + idx;
                const highlighted = citation.startLine !== undefined
                  && lineNo >= citation.startLine
                  && lineNo <= (citation.endLine ?? citation.startLine);
                return (
                  <div
                    key={lineNo}
                    className="flex px-3"
                    style={{
                      background: highlighted ? 'var(--color-warning-bg)' : undefined,
                      borderLeft: highlighted ? '2px solid var(--color-warning)' : '2px solid transparent',
                    }}
                  >
                    <span className="w-9 shrink-0 select-none text-right pr-3 opacity-55">{lineNo}</span>
                    <span className="whitespace-pre-wrap break-words flex-1">{line || ' '}</span>
                  </div>
                );
              })}
            </div>

            {data.links && data.links.length > 0 && (
              <div className="space-y-1.5 pt-1">
                <div className="font-semibold" style={{ color: 'var(--color-text-secondary)' }}>Linked documents</div>
                <div className="space-y-1">
                  {data.links.map(link => (
                    <button
                      key={link.doc_id}
                      type="button"
                      onClick={() => {
                        if (onNavigateCitation) {
                          onNavigateCitation({
                            raw: `kb:${citation.kbId}:${link.doc_id}@v1`,
                            kbId: citation.kbId,
                            docId: link.doc_id,
                            version: 1,
                          });
                        } else {
                          navigate(`/knowledge/${encodeURIComponent(citation.kbId)}?doc=${encodeURIComponent(link.doc_id)}`);
                        }
                      }}
                      className="w-full text-left px-2.5 py-1.5 rounded-lg border hover:border-[var(--color-primary)] cursor-pointer"
                      style={{ borderColor: 'var(--color-border)', background: 'var(--color-bg)' }}
                    >
                      <div className="font-medium truncate">{link.title}</div>
                      <div className="font-mono text-[10px] truncate" style={{ color: 'var(--color-text-muted)' }}>{link.path}</div>
                    </button>
                  ))}
                </div>
              </div>
            )}
          </>
        )}
      </div>

      <div className="p-3 border-t flex gap-2 shrink-0 text-xs" style={{ borderColor: 'var(--color-border)' }}>
        <button
          type="button"
          onClick={() => navigate(`/knowledge/${encodeURIComponent(citation.kbId)}?doc=${encodeURIComponent(citation.docId)}&version=${citation.version}`)}
          className="flex-1 inline-flex items-center justify-center gap-1.5 py-1.5 rounded-lg font-medium text-white cursor-pointer"
          style={{ background: 'var(--color-primary)' }}
        >
          Open in Knowledge <ExternalLink size={12} />
        </button>
      </div>
    </aside>
  );
}

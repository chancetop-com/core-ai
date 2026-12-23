import { useEffect, useState } from 'react';
import { Loader2, RotateCcw } from 'lucide-react';
import { fetchBlob, fileIdOf, needsAuthFetch, shareTokenOf } from '../../../api/authedBlob';
import ImageCanvasEditor from '../../../components/ImageCanvasEditor';
import { sharedFileUrl } from '../../../api/sessionShares';
import ChatImagePreview, { INLINE_IMAGE_CLASS, type ChatImageVariant } from './ChatImagePreview';

export const DEFAULT_INLINE_IMAGE_CLASS = INLINE_IMAGE_CLASS;

interface Props {
  src?: string;
  alt?: string;
  /** Visual size preset: defaults to 'inline'. */
  variant?: ChatImageVariant;
  /** Optional image class override. */
  className?: string;
  /** Optional outer wrapper class override. */
  wrapperClassName?: string;
  readOnly?: boolean;
}

interface EditTarget {
  fileId: string | null;
  shareToken: string | null;
  sourceUrl: string | null;
}

export default function AuthedImage({ src, alt, variant = 'inline', className, wrapperClassName, readOnly = false }: Props) {
  const [retryCount, setRetryCount] = useState(0);
  const requestKey = src ? `${readOnly ? 'ro' : 'rw'}:${src}#${retryCount}` : null;
  const syncError = src && readOnly && !sharedFileUrl(src) ? 'Image is not included in this share.' : null;
  const syncResolved = src && !readOnly && !needsAuthFetch(src) ? src : null;
  const needsAsyncLoad = !!src && !syncError && !syncResolved;

  const [fetched, setFetched] = useState<{ key: string; resolved: string | null; error: string | null } | null>(null);
  const [editorSrc, setEditorSrc] = useState<string | null>(null);
  const editTarget = readOnly ? null : editTargetOf(src);
  const editorOpen = editorSrc !== null && editorSrc === src && editTarget !== null;

  useEffect(() => {
    if (!needsAsyncLoad || !src || !requestKey) return;
    let cancelled = false;
    let createdUrl: string | null = null;
    const load = readOnly
      ? fetch(src, { credentials: 'omit', cache: 'no-store', referrerPolicy: 'no-referrer' }).then(response => {
        if (!response.ok) throw new Error('Shared image is unavailable.');
        return response.blob();
      })
      : fetchBlob(src);
    load.then(blob => {
      if (cancelled) return;
      createdUrl = URL.createObjectURL(blob);
      setFetched({ key: requestKey, resolved: createdUrl, error: null });
    }).catch(err => {
      if (cancelled) return;
      setFetched({ key: requestKey, resolved: null, error: err instanceof Error ? err.message : String(err) });
    });
    return () => {
      cancelled = true;
      if (createdUrl) URL.revokeObjectURL(createdUrl);
    };
  }, [needsAsyncLoad, src, readOnly, requestKey]);

  const asyncState = fetched && fetched.key === requestKey ? fetched : null;
  const resolved = syncResolved ?? asyncState?.resolved ?? null;
  const error = syncError ?? asyncState?.error ?? null;

  if (error) {
    return (
      <span className="inline-flex items-center gap-2 px-3 py-2 my-2 rounded-lg border text-xs"
        style={{ borderColor: 'var(--color-error)', background: 'var(--color-error)' + '12', color: 'var(--color-text-secondary)' }}
        title={src}>
        <span style={{ color: 'var(--color-error)' }}>⚠</span>
        <span>Failed to load image: {error}</span>
        {!syncError && (
          <button
            type="button"
            onClick={() => setRetryCount(prev => prev + 1)}
            className="inline-flex items-center gap-1 rounded border px-1.5 py-0.5 text-[11px] cursor-pointer hover:opacity-80"
            style={{ borderColor: 'var(--color-border)', color: 'var(--color-text)' }}>
            <RotateCcw size={11} /> Retry
          </button>
        )}
      </span>
    );
  }
  if (!resolved) {
    return (
      <span className="inline-flex items-center gap-2 text-xs my-2" style={{ color: 'var(--color-text-muted)' }}>
        <Loader2 size={14} className="animate-spin" /> Loading image…
      </span>
    );
  }

  return (
    <>
      <ChatImagePreview
        src={resolved}
        alt={alt}
        variant={variant}
        className={className}
        wrapperClassName={wrapperClassName}
        downloadSource={src}
        onEdit={editTarget && src ? () => setEditorSrc(src) : undefined}
      />
      {editorOpen && editTarget && (
        <ImageCanvasEditor
          fileId={editTarget.fileId ?? undefined}
          shareToken={editTarget.shareToken ?? undefined}
          sourceUrl={editTarget.sourceUrl ?? undefined}
          src={src ?? ''}
          blobUrl={resolved}
          onClose={() => setEditorSrc(null)}
        />
      )}
    </>
  );
}

function editTargetOf(src?: string): EditTarget | null {
  if (!src) return null;
  const fileId = fileIdOf(src);
  if (fileId) return { fileId, shareToken: null, sourceUrl: null };
  const shareToken = shareTokenOf(src);
  if (shareToken) return { fileId: null, shareToken, sourceUrl: null };
  // an uploaded attachment lives only in object storage; the server reads it from there and refuses
  // anything that is not platform storage, so the button may appear before that check
  if (/^https?:\/\//i.test(src)) return { fileId: null, shareToken: null, sourceUrl: src };
  return null;
}

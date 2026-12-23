import { useCallback, useRef, useState } from 'react';
import type { MouseEvent as ReactMouseEvent, SyntheticEvent } from 'react';
import { Lasso, RotateCcw, ZoomIn } from 'lucide-react';
import ImageLightbox from './ImageLightbox';

export type ChatImageVariant = 'inline' | 'compact' | 'thumbnail';

export const INLINE_IMAGE_CLASS =
  'block w-auto h-auto max-w-[min(100%,360px)] max-h-[min(240px,32dvh)] rounded-lg border cursor-zoom-in transition-shadow hover:shadow-md';

export const COMPACT_IMAGE_CLASS =
  'block w-auto h-auto max-w-[min(100%,320px)] max-h-[min(200px,30dvh)] rounded-lg border cursor-zoom-in transition-shadow hover:shadow-md';

export const THUMBNAIL_IMAGE_CLASS =
  'block w-full h-24 object-cover cursor-zoom-in';

const VARIANT_IMAGE_CLASS: Record<ChatImageVariant, string> = {
  inline: INLINE_IMAGE_CLASS,
  compact: COMPACT_IMAGE_CLASS,
  thumbnail: THUMBNAIL_IMAGE_CLASS,
};

const VARIANT_WRAPPER_CLASS: Record<ChatImageVariant, string> = {
  inline: 'relative inline-block max-w-full align-top group/image my-2',
  compact: 'relative inline-block max-w-full align-top group/image my-1.5',
  thumbnail: 'relative block group/image',
};

export interface ChatImagePreviewProps {
  src: string;
  alt?: string;
  variant?: ChatImageVariant;
  className?: string;
  wrapperClassName?: string;
  downloadSource?: string;
  onEdit?: () => void;
}

export default function ChatImagePreview({
  src,
  alt,
  variant = 'inline',
  className,
  wrapperClassName,
  downloadSource,
  onEdit,
}: ChatImagePreviewProps) {
  const [lightboxState, setLightboxState] = useState<{ open: boolean; src: string }>({ open: false, src: '' });
  const [loadedMeta, setLoadedMeta] = useState<{ src: string; width: number; height: number } | null>(null);
  const [failedState, setFailedState] = useState<{ src: string; attempt: number } | null>(null);
  const [retryCount, setRetryCount] = useState(0);
  const triggerRef = useRef<HTMLButtonElement>(null);

  const lightboxOpen = lightboxState.open && lightboxState.src === src;
  const loadFailed = failedState !== null && failedState.src === src && failedState.attempt === retryCount;
  const naturalSize = loadedMeta && loadedMeta.src === src
    ? { width: loadedMeta.width, height: loadedMeta.height }
    : null;
  const isTinyImage = naturalSize !== null && naturalSize.width > 0 && naturalSize.height > 0
    && naturalSize.width < 64 && naturalSize.height < 64;
  const isTallImage = naturalSize !== null && naturalSize.width > 0
    && naturalSize.height / naturalSize.width >= 2.2 && naturalSize.height > 600;

  const openLightbox = useCallback((e: ReactMouseEvent<HTMLButtonElement>) => {
    e.preventDefault();
    e.stopPropagation();
    setLightboxState({ open: true, src });
  }, [src]);

  const closeLightbox = useCallback(() => {
    setLightboxState({ open: false, src: '' });
  }, []);

  const handleLoad = (e: SyntheticEvent<HTMLImageElement>) => {
    const { naturalWidth, naturalHeight } = e.currentTarget;
    setLoadedMeta({ src, width: naturalWidth, height: naturalHeight });
  };

  const handleError = () => {
    setFailedState({ src, attempt: retryCount });
  };

  const handleRetry = (e: ReactMouseEvent<HTMLButtonElement>) => {
    e.preventDefault();
    e.stopPropagation();
    setRetryCount(prev => prev + 1);
  };

  if (loadFailed) {
    return (
      <span
        className="inline-flex items-center gap-2 px-3 py-2 my-2 rounded-lg border text-xs"
        style={{
          borderColor: 'var(--color-error)',
          background: 'var(--color-error)' + '12',
          color: 'var(--color-text-secondary)',
        }}
        title={downloadSource ?? src}
      >
        <span style={{ color: 'var(--color-error)' }}>⚠</span>
        <span>Failed to load image{alt ? ` (${alt})` : ''}</span>
        <button
          type="button"
          onClick={handleRetry}
          className="inline-flex items-center gap-1 rounded border px-1.5 py-0.5 text-[11px] cursor-pointer hover:opacity-80"
          style={{ borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
        >
          <RotateCcw size={11} /> Retry
        </button>
      </span>
    );
  }

  const resolvedWrapperClass = wrapperClassName ?? VARIANT_WRAPPER_CLASS[variant];
  const resolvedImageClass = className ?? VARIANT_IMAGE_CLASS[variant];
  const buttonLabel = alt ? `Enlarge image: ${alt}` : 'Enlarge image';

  return (
    <>
      <span className={resolvedWrapperClass}>
        <button
          ref={triggerRef}
          type="button"
          aria-label={buttonLabel}
          title={alt ? `${alt} (点击放大)` : '点击放大'}
          onClick={openLightbox}
          className={`m-0 border-0 bg-transparent p-0 text-left focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--color-primary)] ${variant === 'thumbnail' ? 'block w-full' : 'block max-w-full rounded-lg'}`}
        >
          <img
            key={`${src}#${retryCount}`}
            src={src}
            alt={alt}
            className={resolvedImageClass}
            onLoad={handleLoad}
            onError={handleError}
          />
        </button>
        {!isTinyImage && (
          <span
            aria-hidden="true"
            className={`pointer-events-none absolute bottom-1.5 right-1.5 inline-flex items-center justify-center p-1 rounded-md text-[11px] transition-opacity ${isTallImage ? 'opacity-85 group-hover/image:opacity-100' : 'opacity-0 group-hover/image:opacity-100'}`}
            style={{ background: 'rgba(0,0,0,0.65)', color: 'white' }}>
            <ZoomIn size={12} />
          </span>
        )}
        {onEdit && !isTinyImage && (
          <button
            type="button"
            onClick={(e) => {
              e.preventDefault();
              e.stopPropagation();
              onEdit();
            }}
            className="absolute top-2 right-2 inline-flex items-center gap-1 px-2 py-1 rounded-md text-xs opacity-0 group-hover/image:opacity-100 focus:opacity-100 transition-opacity cursor-pointer"
            style={{ background: 'rgba(0,0,0,0.65)', color: 'white' }}
            title="圈选编辑">
            <Lasso size={12} /> 圈选编辑
          </button>
        )}
      </span>
      {lightboxOpen && (
        <ImageLightbox
          src={src}
          alt={alt}
          downloadSource={downloadSource}
          naturalSize={naturalSize}
          returnFocusTo={triggerRef}
          onEdit={onEdit}
          onClose={closeLightbox}
        />
      )}
    </>
  );
}

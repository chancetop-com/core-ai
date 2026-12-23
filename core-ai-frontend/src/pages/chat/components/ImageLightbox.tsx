import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { MouseEvent as ReactMouseEvent, PointerEvent as ReactPointerEvent, RefObject } from 'react';
import { createPortal } from 'react-dom';
import { Download, Lasso, Maximize2, MoveHorizontal, RotateCcw, Scan, X as CloseIcon, ZoomIn, ZoomOut } from 'lucide-react';

export type LightboxViewMode = 'fit' | 'fit-width' | 'actual';

export interface ImageLightboxProps {
  src: string;
  alt?: string;
  downloadSource?: string;
  naturalSize?: { width: number; height: number } | null;
  returnFocusTo?: RefObject<HTMLElement | null>;
  onEdit?: () => void;
  onClose: () => void;
}

const MIN_ZOOM = 0.5;
const MAX_ZOOM = 4;
const ZOOM_STEP = 0.25;
const DOUBLE_CLICK_ZOOM = 2;

function clampZoom(value: number): number {
  return Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, Math.round(value * 100) / 100));
}

function suggestDownloadName(alt?: string, source?: string): string {
  const cleanAlt = alt?.trim();
  if (cleanAlt && /\.[a-z0-9]{2,5}$/i.test(cleanAlt)) {
    return cleanAlt.replace(/[\\/]/g, '_');
  }
  if (source) {
    try {
      const pathname = new URL(source, 'http://localhost').pathname;
      const last = decodeURIComponent(pathname.split('/').filter(Boolean).pop() ?? '');
      if (last && last !== 'content' && /\.[a-z0-9]{2,5}$/i.test(last)) {
        return last;
      }
    } catch {
      // fall back to alt or generic filename
    }
  }
  return cleanAlt ? `${cleanAlt.replace(/[\\/]/g, '_')}.png` : 'image.png';
}

export default function ImageLightbox({
  src,
  alt,
  downloadSource,
  naturalSize,
  returnFocusTo,
  onEdit,
  onClose,
}: ImageLightboxProps) {
  const [mode, setMode] = useState<LightboxViewMode>('fit');
  const [zoom, setZoom] = useState(1);
  const [pan, setPan] = useState({ x: 0, y: 0 });
  const [dragging, setDragging] = useState(false);
  const dialogRef = useRef<HTMLDialogElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement>(null);
  const dragOriginRef = useRef<{ x: number; y: number; panX: number; panY: number } | null>(null);

  const handleClose = useCallback(() => {
    onClose();
  }, [onClose]);

  const resetToFit = useCallback(() => {
    setMode('fit');
    setZoom(1);
    setPan({ x: 0, y: 0 });
    setDragging(false);
    dragOriginRef.current = null;
  }, []);

  const switchMode = useCallback((nextMode: LightboxViewMode) => {
    setMode(nextMode);
    setZoom(1);
    setPan({ x: 0, y: 0 });
    setDragging(false);
    dragOriginRef.current = null;
  }, []);

  const updateZoom = useCallback((nextZoom: number) => {
    const clamped = clampZoom(nextZoom);
    setMode('fit');
    setZoom(clamped);
    if (clamped <= 1) {
      setPan({ x: 0, y: 0 });
    }
  }, []);

  useLayoutEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog) return;
    if (typeof dialog.showModal === 'function') {
      if (!dialog.open) dialog.showModal();
    } else {
      dialog.setAttribute('open', '');
    }
    closeButtonRef.current?.focus({ preventScroll: true });
    return () => {
      if (typeof dialog.close === 'function' && dialog.open) {
        dialog.close();
      } else {
        dialog.removeAttribute('open');
      }
      returnFocusTo?.current?.focus({ preventScroll: true });
    };
  }, [returnFocusTo]);

  useEffect(() => {
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault();
        handleClose();
      } else if (e.key === '+' || e.key === '=') {
        e.preventDefault();
        setMode('fit');
        setZoom(prev => clampZoom(prev + ZOOM_STEP));
      } else if (e.key === '-' || e.key === '_') {
        e.preventDefault();
        setMode('fit');
        setZoom(prev => {
          const next = clampZoom(prev - ZOOM_STEP);
          if (next <= 1) setPan({ x: 0, y: 0 });
          return next;
        });
      } else if (e.key === '0') {
        e.preventDefault();
        resetToFit();
      } else if (e.key === '1') {
        e.preventDefault();
        setMode(prev => (prev === 'actual' ? 'fit' : 'actual'));
        setZoom(1);
        setPan({ x: 0, y: 0 });
      }
    };
    window.addEventListener('keydown', onKey);
    return () => {
      window.removeEventListener('keydown', onKey);
      document.body.style.overflow = prevOverflow;
    };
  }, [handleClose, resetToFit]);

  // Wheel zoom only in 'fit' mode; 'fit-width' and 'actual' use native scroll for long images.
  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog || mode !== 'fit') return;
    const onWheel = (e: WheelEvent) => {
      e.preventDefault();
      const delta = e.deltaY < 0 ? ZOOM_STEP : -ZOOM_STEP;
      setZoom(prev => {
        const next = clampZoom(prev + delta);
        if (next <= 1) setPan({ x: 0, y: 0 });
        return next;
      });
    };
    dialog.addEventListener('wheel', onWheel, { passive: false });
    return () => dialog.removeEventListener('wheel', onWheel);
  }, [mode]);

  const handlePointerDown = (e: ReactPointerEvent<HTMLImageElement>) => {
    if (mode !== 'fit' || zoom <= 1 || e.button !== 0) return;
    e.stopPropagation();
    e.currentTarget.setPointerCapture?.(e.pointerId);
    dragOriginRef.current = { x: e.clientX, y: e.clientY, panX: pan.x, panY: pan.y };
    setDragging(true);
  };

  const handlePointerMove = (e: ReactPointerEvent<HTMLImageElement>) => {
    const origin = dragOriginRef.current;
    if (!origin) return;
    setPan({ x: origin.panX + (e.clientX - origin.x), y: origin.panY + (e.clientY - origin.y) });
  };

  const handlePointerUp = () => {
    if (!dragOriginRef.current) return;
    dragOriginRef.current = null;
    setDragging(false);
  };

  const handleDoubleClick = (e: ReactMouseEvent<HTMLImageElement>) => {
    e.stopPropagation();
    if (mode !== 'fit') {
      resetToFit();
      return;
    }
    if (zoom > 1) {
      resetToFit();
    } else {
      updateZoom(DOUBLE_CLICK_ZOOM);
    }
  };

  const downloadName = suggestDownloadName(alt, downloadSource ?? src);
  const canDownloadDirectly = src.startsWith('blob:') || src.startsWith('data:');
  const dimensionsLabel = naturalSize && naturalSize.width > 0 && naturalSize.height > 0
    ? `${naturalSize.width} × ${naturalSize.height}`
    : null;
  const isScrollableMode = mode === 'fit-width' || mode === 'actual';

  const modeButtonStyle = (active: boolean) => ({
    background: active ? 'rgba(255,255,255,0.22)' : 'transparent',
    color: active ? 'white' : 'rgba(255,255,255,0.78)',
  });

  return createPortal(
    <dialog
      ref={dialogRef}
      aria-modal="true"
      aria-label={alt || 'Image preview'}
      onCancel={(e) => {
        e.preventDefault();
        handleClose();
      }}
      className="fixed inset-0 z-[1000] m-0 h-screen w-screen max-h-none max-w-none border-0 bg-transparent p-0 overflow-hidden"
    >
      <div
        className={`relative h-full w-full select-none ${isScrollableMode ? 'overflow-auto' : 'flex items-center justify-center overflow-hidden cursor-zoom-out'}`}
        style={{ background: 'rgba(0,0,0,0.86)' }}
        onClick={handleClose}
      >
        {(alt || dimensionsLabel) && (
          <div
            className="pointer-events-none fixed top-4 left-4 z-10 inline-flex max-w-[65vw] items-center gap-2 rounded-md px-3 py-1.5 text-xs"
            style={{ background: 'rgba(24,24,27,0.78)', color: 'rgba(255,255,255,0.92)', border: '1px solid rgba(255,255,255,0.12)' }}>
            {alt && <span className="truncate">{alt}</span>}
            {dimensionsLabel && (
              <span className="shrink-0 font-mono text-[11px]" style={{ color: 'rgba(255,255,255,0.65)' }}>
                {dimensionsLabel}
              </span>
            )}
          </div>
        )}
        <button
          ref={closeButtonRef}
          type="button"
          aria-label="Close"
          className="fixed top-4 right-4 z-10 p-2 rounded-full cursor-pointer hover:opacity-80"
          style={{ background: 'rgba(255,255,255,0.14)', color: 'white' }}
          onClick={(e) => { e.stopPropagation(); handleClose(); }}
        >
          <CloseIcon size={20} />
        </button>

        {isScrollableMode ? (
          <div className="flex min-h-full min-w-full items-start justify-center px-6 pt-16 pb-20">
            <img
              src={src}
              alt={alt}
              data-view-mode={mode}
              draggable={false}
              className={mode === 'fit-width'
                ? 'block h-auto w-full max-w-[min(92vw,1080px)] rounded cursor-default select-none'
                : 'block max-h-none max-w-none rounded cursor-default select-none'}
              onClick={(e) => e.stopPropagation()}
              onDoubleClick={handleDoubleClick}
            />
          </div>
        ) : (
          <img
            src={src}
            alt={alt}
            data-view-mode={mode}
            draggable={false}
            className="max-w-[90vw] max-h-[80vh] object-contain select-none"
            style={{
              transform: `translate3d(${pan.x}px, ${pan.y}px, 0) scale(${zoom})`,
              transition: dragging ? 'none' : 'transform 150ms ease-out',
              cursor: zoom > 1 ? (dragging ? 'grabbing' : 'grab') : 'zoom-in',
            }}
            onClick={(e) => e.stopPropagation()}
            onDoubleClick={handleDoubleClick}
            onPointerDown={handlePointerDown}
            onPointerMove={handlePointerMove}
            onPointerUp={handlePointerUp}
            onPointerCancel={handlePointerUp}
          />
        )}

        <div
          className="fixed bottom-5 left-1/2 z-10 -translate-x-1/2 inline-flex max-w-[95vw] flex-wrap items-center justify-center gap-1 rounded-full px-2.5 py-1.5 text-xs shadow-lg cursor-default"
          style={{ background: 'rgba(24,24,27,0.88)', color: 'white', border: '1px solid rgba(255,255,255,0.14)' }}
          onClick={(e) => e.stopPropagation()}
        >
          <button
            type="button"
            aria-label="Zoom out"
            title="缩小 (-)"
            disabled={mode === 'fit' && zoom <= MIN_ZOOM}
            className="p-1.5 rounded-full cursor-pointer hover:bg-white/15 disabled:opacity-40 disabled:cursor-not-allowed"
            onClick={() => updateZoom((mode === 'fit' ? zoom : 1) - ZOOM_STEP)}>
            <ZoomOut size={15} />
          </button>
          <button
            type="button"
            aria-label="Reset zoom"
            title="适应屏幕 (0)"
            className="min-w-[48px] px-1.5 py-1 rounded-md font-mono text-center cursor-pointer hover:bg-white/15"
            onClick={resetToFit}>
            {mode === 'fit' ? `${Math.round(zoom * 100)}%` : mode === 'actual' ? '1:1' : '宽'}
          </button>
          <button
            type="button"
            aria-label="Zoom in"
            title="放大 (+)"
            disabled={mode === 'fit' && zoom >= MAX_ZOOM}
            className="p-1.5 rounded-full cursor-pointer hover:bg-white/15 disabled:opacity-40 disabled:cursor-not-allowed"
            onClick={() => updateZoom((mode === 'fit' ? zoom : 1) + ZOOM_STEP)}>
            <ZoomIn size={15} />
          </button>
          {mode === 'fit' && (zoom !== 1 || pan.x !== 0 || pan.y !== 0) && (
            <button
              type="button"
              aria-label="Reset view"
              title="还原视图 (0)"
              className="p-1.5 rounded-full cursor-pointer hover:bg-white/15"
              onClick={resetToFit}>
              <RotateCcw size={14} />
            </button>
          )}
          <span className="mx-1 h-4 w-px bg-white/20" aria-hidden="true" />
          <button
            type="button"
            aria-label="Fit to screen"
            aria-pressed={mode === 'fit'}
            title="适应屏幕 (0)"
            className="inline-flex items-center gap-1 px-2 py-1 rounded-full cursor-pointer hover:bg-white/15"
            style={modeButtonStyle(mode === 'fit')}
            onClick={resetToFit}>
            <Maximize2 size={12} /> 适应屏幕
          </button>
          <button
            type="button"
            aria-label="Fit to width"
            aria-pressed={mode === 'fit-width'}
            title="适应宽度（长图滚动阅读）"
            className="inline-flex items-center gap-1 px-2 py-1 rounded-full cursor-pointer hover:bg-white/15"
            style={modeButtonStyle(mode === 'fit-width')}
            onClick={() => switchMode('fit-width')}>
            <MoveHorizontal size={12} /> 适应宽度
          </button>
          <button
            type="button"
            aria-label="Actual size"
            aria-pressed={mode === 'actual'}
            title="原始尺寸 (1)"
            className="inline-flex items-center gap-1 px-2 py-1 rounded-full cursor-pointer hover:bg-white/15"
            style={modeButtonStyle(mode === 'actual')}
            onClick={() => switchMode('actual')}>
            <Scan size={12} /> 原始尺寸
          </button>
          <span className="mx-1 h-4 w-px bg-white/20" aria-hidden="true" />
          <a
            href={src}
            download={canDownloadDirectly ? downloadName : undefined}
            target={canDownloadDirectly ? undefined : '_blank'}
            rel={canDownloadDirectly ? undefined : 'noopener noreferrer'}
            aria-label="Download image"
            title="下载图片"
            className="p-1.5 rounded-full hover:bg-white/15"
            style={{ color: 'white' }}>
            <Download size={15} />
          </a>
          {onEdit && (
            <>
              <span className="mx-1 h-4 w-px bg-white/20" aria-hidden="true" />
              <button
                type="button"
                className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full text-xs cursor-pointer hover:bg-white/15"
                style={{ color: 'white' }}
                onClick={() => {
                  handleClose();
                  onEdit();
                }}>
                <Lasso size={13} /> 圈选编辑
              </button>
            </>
          )}
        </div>
      </div>
    </dialog>,
    document.body,
  );
}

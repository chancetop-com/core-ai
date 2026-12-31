// Reusable interactive image viewer, full-window lightbox, clipboard/save helpers and right-click
// image context menu shared across the artifact panel, chat transcript, attachments, remote chat
// and the Files panel.
import {
  canPan,
  clampPan,
  computeFitScale,
  doubleClickZoomTarget,
  effectiveScale,
  formatZoomPercent,
  initialZoomState,
  stepZoom,
  wheelZoomScale,
  zoomAroundPoint,
  type ImageZoomState,
  type RectSize,
} from './imageZoom';

export interface ImageBridge {
  copyImage(input: { workspace?: string; relativePath?: string; dataUrl?: string }): Promise<{ ok: boolean; unsupported?: boolean; error?: string }>;
  copyImageAt(x: number, y: number): Promise<boolean>;
  saveFile(input: { workspace?: string; relativePath?: string; dataUrl?: string; defaultName?: string }): Promise<{ ok: boolean; canceled?: boolean; path?: string; error?: string }>;
  copyPath(workspace: string, relativePath: string): Promise<string | null>;
  revealPath(workspace: string, relativePath: string): Promise<void>;
  openPath(workspace: string, relativePath: string): Promise<string | null>;
}

export interface ImageAsset {
  src: string;
  name: string;
  size?: number;
  workspace?: string | null;
  relativePath?: string | null;
  imgEl?: HTMLImageElement | null;
}

export interface ImageViewerCallbacks {
  bridge: ImageBridge;
  toast(text: string, kind?: string): void;
  onOpenInPanel?: (relativePath: string) => void;
  onLightboxOpen?: () => void;
  onLightboxClose?: () => void;
}

export interface ImageViewerOptions {
  asset: ImageAsset;
  callbacks: ImageViewerCallbacks;
  variant: 'panel' | 'lightbox';
  onError?: () => void;
  onLoad?: (naturalWidth: number, naturalHeight: number) => void;
  onExpand?: () => void;
  onBackdropClick?: () => void;
}

export interface ImageViewerHandle {
  root: HTMLElement;
  img: HTMLImageElement;
  zoomIn(): void;
  zoomOut(): void;
  fit(): void;
  actualSize(): void;
  getState(): { mode: 'fit' | 'custom'; scale: number; fitScale: number; panX: number; panY: number };
  destroy(): void;
}

const SVG_NS = 'http://www.w3.org/2000/svg';

const VIEWER_ICONS = {
  copy: '<rect x="9" y="9" width="13" height="13" rx="2" ry="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>',
  check: '<polyline points="20 6 9 17 4 12"/>',
  download: '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><polyline points="7 10 12 15 17 10"/><line x1="12" y1="15" x2="12" y2="3"/>',
  'zoom-in': '<circle cx="11" cy="11" r="7"/><line x1="20" y1="20" x2="16.5" y2="16.5"/><line x1="11" y1="8" x2="11" y2="14"/><line x1="8" y1="11" x2="14" y2="11"/>',
  'zoom-out': '<circle cx="11" cy="11" r="7"/><line x1="20" y1="20" x2="16.5" y2="16.5"/><line x1="8" y1="11" x2="14" y2="11"/>',
  plus: '<line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>',
  minus: '<line x1="5" y1="12" x2="19" y2="12"/>',
  maximize: '<polyline points="15 3 21 3 21 9"/><polyline points="9 21 3 21 3 15"/><line x1="21" y1="3" x2="14" y2="10"/><line x1="3" y1="21" x2="10" y2="14"/>',
  folder: '<path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z"/>',
  'external-link': '<path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"/><polyline points="15 3 21 3 21 9"/><line x1="10" y1="14" x2="21" y2="3"/>',
  'panel-right': '<rect x="3" y="4" width="18" height="16" rx="2"/><line x1="15" y1="4" x2="15" y2="20"/>',
  link: '<path d="M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71"/><path d="M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71"/>',
  x: '<line x1="18" y1="6" x2="6" y2="18"/><line x1="6" y1="6" x2="18" y2="18"/>',
  fit: '<path d="M8 3H5a2 2 0 0 0-2 2v3"/><path d="M21 8V5a2 2 0 0 0-2-2h-3"/><path d="M3 16v3a2 2 0 0 0 2 2h3"/><path d="M16 21h3a2 2 0 0 0 2-2v-3"/>',
};

function viewerIcon(name: keyof typeof VIEWER_ICONS): SVGElement {
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '2');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');
  svg.setAttribute('aria-hidden', 'true');
  svg.classList.add('ic');
  svg.innerHTML = VIEWER_ICONS[name];
  return svg;
}

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

function fmtBytes(size?: number): string {
  if (!size || size <= 0) return '';
  if (size < 1024) return `${size} B`;
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`;
  return `${(size / 1024 / 1024).toFixed(1)} MB`;
}

async function rasterizeImageToPngDataUrl(imgEl: HTMLImageElement | null | undefined, src: string): Promise<string | null> {
  // Prefer drawing directly from a fetched blob so cross-origin `coreai-artifact://` (which sets
  // ACAO: *) never taints the canvas even when the <img> tag had no crossOrigin attribute.
  if (src && !src.startsWith('data:image/svg')) {
    try {
      const response = await fetch(src);
      if (response.ok) {
        const blob = await response.blob();
        if (typeof createImageBitmap === 'function' && blob.type !== 'image/svg+xml') {
          const bitmap = await createImageBitmap(blob);
          try {
            const canvas = document.createElement('canvas');
            canvas.width = Math.max(1, bitmap.width);
            canvas.height = Math.max(1, bitmap.height);
            const ctx = canvas.getContext('2d');
            if (ctx) {
              ctx.drawImage(bitmap, 0, 0);
              return canvas.toDataURL('image/png');
            }
          } finally {
            bitmap.close();
          }
        }
      }
    } catch {
      // Fall through to direct <img> canvas rasterization (handles SVG or CORS-restricted images).
    }
  }
  if (imgEl && imgEl.complete && (imgEl.naturalWidth > 0 || imgEl.width > 0)) {
    try {
      const width = imgEl.naturalWidth || imgEl.width || 1024;
      const height = imgEl.naturalHeight || imgEl.height || 1024;
      const canvas = document.createElement('canvas');
      canvas.width = width;
      canvas.height = height;
      const ctx = canvas.getContext('2d');
      if (ctx) {
        ctx.drawImage(imgEl, 0, 0, width, height);
        return canvas.toDataURL('image/png');
      }
    } catch {
      return null;
    }
  }
  return null;
}

/**
 * Copies the actual image bitmap to the OS clipboard. Local workspace files copy at full native
 * resolution from disk; formats nativeImage cannot decode (WebP/SVG/GIF) automatically fall back
 * to full-resolution PNG rasterization; cross-origin remote images fall back to Chromium copyImageAt.
 */
export async function copyImageAsset(
  asset: ImageAsset,
  callbacks: Pick<ImageViewerCallbacks, 'bridge' | 'toast'>,
  point?: { x: number; y: number },
): Promise<boolean> {
  const { bridge, toast } = callbacks;
  if (asset.workspace && asset.relativePath) {
    const native = await bridge.copyImage({ workspace: asset.workspace, relativePath: asset.relativePath });
    if (native.ok) {
      toast('Image copied');
      return true;
    }
    if (!native.unsupported) {
      toast(native.error ? `Could not copy image: ${native.error}` : 'Could not copy image', 'error');
      return false;
    }
  }

  if (asset.src.startsWith('data:image/')) {
    const direct = await bridge.copyImage({ dataUrl: asset.src });
    if (direct.ok) {
      toast('Image copied');
      return true;
    }
  }

  const pngDataUrl = await rasterizeImageToPngDataUrl(asset.imgEl, asset.src);
  if (pngDataUrl) {
    const copied = await bridge.copyImage({ dataUrl: pngDataUrl });
    if (copied.ok) {
      toast('Image copied');
      return true;
    }
  }

  const fallbackPoint = point ?? imageElementCenter(asset.imgEl);
  if (fallbackPoint) {
    const ok = await bridge.copyImageAt(fallbackPoint.x, fallbackPoint.y);
    if (ok) {
      toast('Image copied');
      return true;
    }
  }

  toast('Could not copy image', 'error');
  return false;
}

function imageElementCenter(imgEl: HTMLImageElement | null | undefined): { x: number; y: number } | null {
  if (!imgEl || !imgEl.isConnected) return null;
  const rect = imgEl.getBoundingClientRect();
  if (rect.width < 2 || rect.height < 2) return null;
  return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
}

/** Opens the native Save As dialog for an image (lossless original copy for workspace files). */
export async function saveImageAsset(
  asset: ImageAsset,
  callbacks: Pick<ImageViewerCallbacks, 'bridge' | 'toast'>,
): Promise<boolean> {
  const { bridge, toast } = callbacks;
  let result: { ok: boolean; canceled?: boolean; path?: string; error?: string };
  if (asset.workspace && asset.relativePath) {
    result = await bridge.saveFile({
      workspace: asset.workspace,
      relativePath: asset.relativePath,
      defaultName: asset.name,
    });
  } else if (asset.src.startsWith('data:image/')) {
    result = await bridge.saveFile({ dataUrl: asset.src, defaultName: asset.name });
  } else {
    const pngDataUrl = await rasterizeImageToPngDataUrl(asset.imgEl, asset.src);
    if (!pngDataUrl) {
      toast('Could not export this image', 'error');
      return false;
    }
    result = await bridge.saveFile({ dataUrl: pngDataUrl, defaultName: asset.name });
  }
  if (result.ok) {
    toast('Image saved');
    return true;
  }
  if (!result.canceled) {
    toast(result.error ? `Could not save image: ${result.error}` : 'Could not save image', 'error');
  }
  return false;
}

// --- Right-click image context menu ---------------------------------------------------------

let activeImageMenu: HTMLElement | null = null;
let disposeImageMenu: (() => void) | null = null;

export function closeImageContextMenu(): void {
  activeImageMenu?.remove();
  activeImageMenu = null;
  disposeImageMenu?.();
  disposeImageMenu = null;
}

export interface ImageContextMenuOptions {
  x: number;
  y: number;
  asset: ImageAsset;
  callbacks: ImageViewerCallbacks;
  inLightbox?: boolean;
  onExpand?: () => void;
  viewer?: Pick<ImageViewerHandle, 'zoomIn' | 'zoomOut' | 'fit' | 'actualSize'>;
}

export function openImageContextMenu(options: ImageContextMenuOptions): void {
  closeImageContextMenu();
  window.dispatchEvent(new CustomEvent('coreai-dismiss-menus'));
  const { x, y, asset, callbacks, inLightbox, onExpand, viewer } = options;
  const menu = el('div', 'image-context-menu');
  menu.setAttribute('role', 'menu');

  const addItem = (
    iconName: keyof typeof VIEWER_ICONS,
    label: string,
    action: () => unknown,
  ): void => {
    const item = el('button', 'image-context-menu-item') as HTMLButtonElement;
    item.type = 'button';
    item.setAttribute('role', 'menuitem');
    item.append(viewerIcon(iconName), el('span', undefined, label));
    item.onclick = () => {
      closeImageContextMenu();
      void action();
    };
    menu.append(item);
  };

  const addSep = (): void => {
    menu.append(el('div', 'image-context-menu-sep'));
  };

  addItem('copy', 'Copy image', () => copyImageAsset(asset, callbacks, { x, y }));
  addItem('download', 'Save image as…', () => saveImageAsset(asset, callbacks));

  if (!inLightbox && onExpand) {
    addItem('maximize', 'View full size', onExpand);
  } else if (viewer) {
    addSep();
    addItem('zoom-in', 'Zoom in', () => viewer.zoomIn());
    addItem('zoom-out', 'Zoom out', () => viewer.zoomOut());
    addItem('fit', 'Fit to view', () => viewer.fit());
  }

  if (asset.workspace && asset.relativePath) {
    const workspace = asset.workspace;
    const relativePath = asset.relativePath;
    addSep();
    if (callbacks.onOpenInPanel) {
      addItem('panel-right', 'Open in side panel', () => callbacks.onOpenInPanel?.(relativePath));
    }
    addItem('link', 'Copy file path', async () => {
      const copied = await callbacks.bridge.copyPath(workspace, relativePath);
      if (copied) callbacks.toast('Path copied');
      else callbacks.toast('Could not copy the path', 'error');
    });
    addItem('folder', 'Reveal in folder', () => callbacks.bridge.revealPath(workspace, relativePath));
    addItem('external-link', 'Open with default app', async () => {
      const err = await callbacks.bridge.openPath(workspace, relativePath);
      if (err) callbacks.toast(`Could not open file: ${err}`, 'error');
    });
  }

  document.body.append(menu);
  const maxLeft = Math.max(8, window.innerWidth - menu.offsetWidth - 8);
  const maxTop = Math.max(8, window.innerHeight - menu.offsetHeight - 8);
  menu.style.left = `${Math.min(Math.max(8, x), maxLeft)}px`;
  menu.style.top = `${Math.min(Math.max(8, y), maxTop)}px`;
  activeImageMenu = menu;

  const onDown = (event: MouseEvent) => {
    if (!menu.contains(event.target as Node)) closeImageContextMenu();
  };
  const onKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      closeImageContextMenu();
    }
  };
  const onDismiss = () => closeImageContextMenu();
  const timer = window.setTimeout(() => {
    if (activeImageMenu === menu) document.addEventListener('mousedown', onDown);
  }, 0);
  // Capture phase so Escape closes the context menu before a parent lightbox closes.
  document.addEventListener('keydown', onKey, true);
  document.addEventListener('scroll', onDismiss, true);
  window.addEventListener('resize', onDismiss);
  window.addEventListener('blur', onDismiss);
  disposeImageMenu = () => {
    window.clearTimeout(timer);
    document.removeEventListener('mousedown', onDown);
    document.removeEventListener('keydown', onKey, true);
    document.removeEventListener('scroll', onDismiss, true);
    window.removeEventListener('resize', onDismiss);
    window.removeEventListener('blur', onDismiss);
  };
}

// --- Interactive Zoom & Pan Image Viewer ----------------------------------------------------

export function createImageViewer(options: ImageViewerOptions): ImageViewerHandle {
  const { asset, callbacks, variant, onError, onLoad, onExpand, onBackdropClick } = options;
  const root = el('div', `image-viewer image-viewer-${variant}`);
  root.tabIndex = 0;

  const stage = el('div', 'image-viewer-stage');
  const img = el('img', 'image-viewer-img is-loading') as HTMLImageElement;
  img.src = asset.src;
  img.alt = asset.name;
  img.draggable = false;
  if (asset.relativePath) img.dataset.artifactPath = asset.relativePath;
  img.dataset.imageName = asset.name;
  if (asset.size) img.dataset.imageSize = String(asset.size);
  stage.append(img);

  const toolbar = el('div', 'image-viewer-toolbar');
  const zoomOutBtn = makeToolBtn('minus', 'Zoom out (-)');
  const zoomLabelBtn = el('button', 'image-viewer-zoom-label', 'Fit') as HTMLButtonElement;
  zoomLabelBtn.type = 'button';
  zoomLabelBtn.title = 'Toggle 100% / Fit (1 / 0)';
  const zoomInBtn = makeToolBtn('plus', 'Zoom in (+)');
  const fitBtn = el('button', 'image-viewer-pill active', 'Fit') as HTMLButtonElement;
  fitBtn.type = 'button';
  fitBtn.title = 'Fit to view (0)';

  const copyBtn = makeToolBtn('copy', 'Copy image', 'Copy');
  const saveBtn = makeToolBtn('download', 'Save image as…', 'Save');

  toolbar.append(zoomOutBtn, zoomLabelBtn, zoomInBtn, fitBtn, el('span', 'image-viewer-sep'), copyBtn, saveBtn);
  if (variant === 'panel' && onExpand) {
    const expandBtn = makeToolBtn('maximize', 'View full size');
    expandBtn.onclick = (event) => {
      event.stopPropagation();
      onExpand();
    };
    toolbar.append(expandBtn);
  } else if (variant === 'lightbox' && asset.workspace && asset.relativePath && callbacks.onOpenInPanel) {
    const relativePath = asset.relativePath;
    const panelBtn = makeToolBtn('panel-right', 'Open in side panel');
    panelBtn.onclick = (event) => {
      event.stopPropagation();
      callbacks.onOpenInPanel?.(relativePath);
    };
    toolbar.append(panelBtn);
  }

  root.append(stage, toolbar);

  const resolvedAsset: ImageAsset = { ...asset, imgEl: img };
  let zoomState: ImageZoomState = initialZoomState();
  let natural: RectSize = { width: 0, height: 0 };
  let fitScale = 1;
  let loaded = false;
  let destroyed = false;
  let copyTimer: number | null = null;

  let dragging = false;
  let activePointerId: number | null = null;
  let dragStartX = 0;
  let dragStartY = 0;
  let panStartX = 0;
  let panStartY = 0;
  let dragMoved = false;

  const padding = variant === 'lightbox' ? 40 : 20;

  const stageSize = (): RectSize => {
    const rect = stage.getBoundingClientRect();
    return {
      width: Math.max(1, rect.width || stage.clientWidth || 1),
      height: Math.max(1, rect.height || stage.clientHeight || 1),
    };
  };

  const applyTransform = (): void => {
    if (!loaded || natural.width <= 0 || natural.height <= 0) return;
    const viewport = stageSize();
    fitScale = computeFitScale(viewport, natural, padding);
    const scale = effectiveScale(zoomState, fitScale);
    if (zoomState.mode === 'fit') {
      zoomState = { mode: 'fit', scale: fitScale, panX: 0, panY: 0 };
    } else {
      const clamped = clampPan(zoomState.panX, zoomState.panY, viewport, natural, scale);
      zoomState = { ...zoomState, scale, panX: clamped.panX, panY: clamped.panY };
    }
    const finalScale = effectiveScale(zoomState, fitScale);
    img.style.width = `${natural.width}px`;
    img.style.height = `${natural.height}px`;
    img.style.transform = `translate(-50%, -50%) translate3d(${zoomState.panX}px, ${zoomState.panY}px, 0) scale(${finalScale})`;
    const pannable = canPan(viewport, natural, finalScale);
    stage.classList.toggle('is-pannable', pannable);
    stage.classList.toggle('is-zoomed', zoomState.mode === 'custom' && finalScale > fitScale * 1.02);
    zoomLabelBtn.textContent = formatZoomPercent(finalScale);
    fitBtn.classList.toggle('active', zoomState.mode === 'fit');
  };

  const zoomToCenter = (nextScale: number): void => {
    if (!loaded) return;
    const viewport = stageSize();
    zoomState = zoomAroundPoint(zoomState, nextScale, viewport.width / 2, viewport.height / 2, viewport, natural, fitScale);
    applyTransform();
  };

  const zoomIn = (): void => {
    if (!loaded) return;
    const current = effectiveScale(zoomState, fitScale);
    zoomToCenter(stepZoom(current, 'in', fitScale));
  };

  const zoomOut = (): void => {
    if (!loaded) return;
    const current = effectiveScale(zoomState, fitScale);
    zoomToCenter(stepZoom(current, 'out', fitScale));
  };

  const fit = (): void => {
    zoomState = initialZoomState();
    applyTransform();
  };

  const actualSize = (): void => {
    if (!loaded) return;
    zoomToCenter(1);
  };

  const triggerCopy = async (): Promise<void> => {
    const ok = await copyImageAsset(resolvedAsset, callbacks);
    if (!ok || !copyBtn.isConnected) return;
    const iconSpan = copyBtn.querySelector('.ic');
    if (iconSpan) iconSpan.replaceWith(viewerIcon('check'));
    copyBtn.classList.add('copied');
    if (copyTimer !== null) window.clearTimeout(copyTimer);
    copyTimer = window.setTimeout(() => {
      if (!copyBtn.isConnected) return;
      const checkEl = copyBtn.querySelector('.ic');
      if (checkEl) checkEl.replaceWith(viewerIcon('copy'));
      copyBtn.classList.remove('copied');
    }, 1200);
  };

  zoomOutBtn.onclick = (event) => {
    event.stopPropagation();
    zoomOut();
  };
  zoomInBtn.onclick = (event) => {
    event.stopPropagation();
    zoomIn();
  };
  fitBtn.onclick = (event) => {
    event.stopPropagation();
    fit();
  };
  zoomLabelBtn.onclick = (event) => {
    event.stopPropagation();
    if (!loaded) return;
    const current = effectiveScale(zoomState, fitScale);
    if (Math.abs(current - 1) < 0.02) fit();
    else actualSize();
  };
  copyBtn.onclick = (event) => {
    event.stopPropagation();
    void triggerCopy();
  };
  saveBtn.onclick = (event) => {
    event.stopPropagation();
    void saveImageAsset(resolvedAsset, callbacks);
  };

  const onImgLoad = (): void => {
    if (destroyed) return;
    natural = {
      width: img.naturalWidth || img.width || 1024,
      height: img.naturalHeight || img.height || 768,
    };
    loaded = true;
    img.classList.remove('is-loading');
    applyTransform();
    onLoad?.(natural.width, natural.height);
  };

  img.addEventListener('load', onImgLoad);
  img.addEventListener('error', () => {
    if (!destroyed) onError?.();
  });
  if (img.complete && img.naturalWidth > 0) {
    queueMicrotask(onImgLoad);
  }

  const onWheel = (event: WheelEvent): void => {
    if (!loaded) return;
    event.preventDefault();
    const rect = stage.getBoundingClientRect();
    const viewport = stageSize();
    const current = effectiveScale(zoomState, fitScale);
    const next = wheelZoomScale(current, event.deltaY, fitScale);
    zoomState = zoomAroundPoint(
      zoomState,
      next,
      event.clientX - rect.left,
      event.clientY - rect.top,
      viewport,
      natural,
      fitScale,
    );
    applyTransform();
  };
  stage.addEventListener('wheel', onWheel, { passive: false });

  const onDblClick = (event: MouseEvent): void => {
    if (!loaded) return;
    event.preventDefault();
    event.stopPropagation();
    const target = doubleClickZoomTarget(zoomState, fitScale);
    if (target.mode === 'fit') {
      fit();
      return;
    }
    const rect = stage.getBoundingClientRect();
    const viewport = stageSize();
    zoomState = zoomAroundPoint(
      zoomState,
      target.scale,
      event.clientX - rect.left,
      event.clientY - rect.top,
      viewport,
      natural,
      fitScale,
    );
    applyTransform();
  };
  stage.addEventListener('dblclick', onDblClick);

  const onPointerDown = (event: PointerEvent): void => {
    if (event.button !== 0 || !loaded) return;
    const viewport = stageSize();
    const scale = effectiveScale(zoomState, fitScale);
    if (!canPan(viewport, natural, scale)) return;
    dragging = true;
    dragMoved = false;
    activePointerId = event.pointerId;
    dragStartX = event.clientX;
    dragStartY = event.clientY;
    panStartX = zoomState.panX;
    panStartY = zoomState.panY;
    stage.classList.add('is-dragging');
    try {
      stage.setPointerCapture(event.pointerId);
    } catch {
      // Synthetic pointer events in tests may have no active pointer capture target.
    }
    event.preventDefault();
  };

  const onPointerMove = (event: PointerEvent): void => {
    if (!dragging || event.pointerId !== activePointerId) return;
    const dx = event.clientX - dragStartX;
    const dy = event.clientY - dragStartY;
    if (Math.hypot(dx, dy) > 4) dragMoved = true;
    const viewport = stageSize();
    const scale = effectiveScale(zoomState, fitScale);
    const clamped = clampPan(panStartX + dx, panStartY + dy, viewport, natural, scale);
    zoomState = { ...zoomState, mode: 'custom', scale, panX: clamped.panX, panY: clamped.panY };
    applyTransform();
  };

  const endDrag = (event: PointerEvent): void => {
    if (!dragging || event.pointerId !== activePointerId) return;
    dragging = false;
    activePointerId = null;
    stage.classList.remove('is-dragging');
    try {
      stage.releasePointerCapture(event.pointerId);
    } catch {
      // ignore
    }
  };

  stage.addEventListener('pointerdown', onPointerDown);
  stage.addEventListener('pointermove', onPointerMove);
  stage.addEventListener('pointerup', endDrag);
  stage.addEventListener('pointercancel', endDrag);

  stage.addEventListener('click', (event) => {
    if (dragMoved) {
      dragMoved = false;
      return;
    }
    // Clicking the empty backdrop outside the image closes a lightbox without closing when the user
    // interacts with the image itself.
    if (variant === 'lightbox' && event.target === stage) {
      onBackdropClick?.();
    }
  });

  const handle: ImageViewerHandle = {
    root,
    img,
    zoomIn,
    zoomOut,
    fit,
    actualSize,
    getState: () => ({
      mode: zoomState.mode,
      scale: effectiveScale(zoomState, fitScale),
      fitScale,
      panX: zoomState.panX,
      panY: zoomState.panY,
    }),
    destroy: () => {
      destroyed = true;
      if (copyTimer !== null) window.clearTimeout(copyTimer);
      observer?.disconnect();
      keyTarget.removeEventListener('keydown', onKeyDownListener);
    },
  };

  const onContextMenu = (event: MouseEvent): void => {
    event.preventDefault();
    event.stopPropagation();
    openImageContextMenu({
      x: event.clientX,
      y: event.clientY,
      asset: resolvedAsset,
      callbacks,
      inLightbox: variant === 'lightbox',
      onExpand,
      viewer: handle,
    });
  };
  stage.addEventListener('contextmenu', onContextMenu);

  const onKeyDown = (event: KeyboardEvent): void => {
    if (destroyed || event.isComposing) return;
    const mod = event.metaKey || event.ctrlKey;
    if (mod && event.key.toLowerCase() === 'c') {
      const selected = window.getSelection()?.toString() ?? '';
      if (!selected) {
        event.preventDefault();
        void triggerCopy();
      }
      return;
    }
    if (mod && event.key.toLowerCase() === 's') {
      event.preventDefault();
      void saveImageAsset(resolvedAsset, callbacks);
      return;
    }
    if (mod || event.altKey) return;
    if (event.key === '+' || event.key === '=') {
      event.preventDefault();
      zoomIn();
    } else if (event.key === '-' || event.key === '_') {
      event.preventDefault();
      zoomOut();
    } else if (event.key === '0') {
      event.preventDefault();
      fit();
    } else if (event.key === '1') {
      event.preventDefault();
      actualSize();
    }
  };
  const onKeyDownListener: EventListener = (event) => onKeyDown(event as KeyboardEvent);
  const keyTarget: EventTarget = variant === 'lightbox' ? document : root;
  keyTarget.addEventListener('keydown', onKeyDownListener);

  let observer: ResizeObserver | null = null;
  if (typeof ResizeObserver === 'function') {
    observer = new ResizeObserver(() => {
      if (!destroyed && loaded) applyTransform();
    });
    observer.observe(stage);
  }

  return handle;
}

function makeToolBtn(iconName: keyof typeof VIEWER_ICONS, title: string, label?: string): HTMLButtonElement {
  const button = el('button', label ? 'image-viewer-btn has-label' : 'image-viewer-btn') as HTMLButtonElement;
  button.type = 'button';
  button.title = title;
  button.setAttribute('aria-label', title);
  button.append(viewerIcon(iconName));
  if (label) button.append(el('span', undefined, label));
  return button;
}

// --- Full-window interactive Lightbox -------------------------------------------------------

let activeLightboxClose: (() => void) | null = null;

export function closeImageLightbox(): void {
  activeLightboxClose?.();
}

export function openImageLightbox(asset: ImageAsset, callbacks: ImageViewerCallbacks): void {
  closeImageLightbox();
  closeImageContextMenu();
  callbacks.onLightboxOpen?.();

  const overlay = el('div', 'attachment-lightbox');
  overlay.setAttribute('role', 'dialog');
  overlay.setAttribute('aria-modal', 'true');
  overlay.setAttribute('aria-label', asset.name);

  const header = el('div', 'lightbox-header');
  const titleWrap = el('div', 'lightbox-title-wrap');
  const title = el('span', 'lightbox-title', asset.name);
  title.title = asset.relativePath || asset.name;
  const meta = el('span', 'lightbox-meta', fmtBytes(asset.size));
  titleWrap.append(title, meta);

  const closeBtn = el('button', 'lightbox-close') as HTMLButtonElement;
  closeBtn.type = 'button';
  closeBtn.title = 'Close (Esc)';
  closeBtn.setAttribute('aria-label', 'Close preview');
  closeBtn.append(viewerIcon('x'));
  header.append(titleWrap, closeBtn);

  const close = (): void => {
    if (activeLightboxClose === close) activeLightboxClose = null;
    closeImageContextMenu();
    viewer.destroy();
    overlay.remove();
    document.removeEventListener('keydown', onKey);
    callbacks.onLightboxClose?.();
  };

  const viewer = createImageViewer({
    asset,
    callbacks: {
      ...callbacks,
      onOpenInPanel: callbacks.onOpenInPanel
        ? (relativePath) => {
            close();
            callbacks.onOpenInPanel?.(relativePath);
          }
        : undefined,
    },
    variant: 'lightbox',
    onLoad: (w, h) => {
      const parts = [`${w} × ${h}`];
      const sizeText = fmtBytes(asset.size);
      if (sizeText) parts.push(sizeText);
      meta.textContent = parts.join(' · ');
    },
    onBackdropClick: close,
  });

  const onKey = (event: KeyboardEvent): void => {
    if (event.key === 'Escape' && !event.defaultPrevented) {
      event.preventDefault();
      close();
    }
  };

  closeBtn.onclick = close;
  overlay.append(header, viewer.root);
  document.body.append(overlay);
  document.addEventListener('keydown', onKey);
  activeLightboxClose = close;
  viewer.root.focus({ preventScroll: true });
}

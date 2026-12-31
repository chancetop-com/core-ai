// Pure zoom and pan geometry for the image viewer and lightbox. Kept DOM-free so the node:test
// suite can verify cursor-anchored zoom, fit sizing, step transitions and pan bounds directly.

export interface ImageZoomState {
  mode: 'fit' | 'custom';
  scale: number;
  panX: number;
  panY: number;
}

export interface RectSize {
  width: number;
  height: number;
}

export const ZOOM_MAX = 8;
export const ZOOM_MIN_FLOOR = 0.1;
export const ZOOM_STEPS = [0.25, 0.5, 0.75, 1, 1.25, 1.5, 2, 3, 4, 6, 8];

export function initialZoomState(): ImageZoomState {
  return { mode: 'fit', scale: 1, panX: 0, panY: 0 };
}

/**
 * Scale that fits the full image inside the stage with breathing room on all sides. Tiny icons are
 * never upscaled above 100% by Fit, so a 48px asset stays crisp instead of turning blurry.
 */
export function computeFitScale(viewport: RectSize, natural: RectSize, padding = 32): number {
  if (natural.width <= 0 || natural.height <= 0) return 1;
  const availW = Math.max(1, viewport.width - padding * 2);
  const availH = Math.max(1, viewport.height - padding * 2);
  return Math.min(1, availW / natural.width, availH / natural.height);
}

export function minZoomScale(fitScale: number): number {
  return Math.max(0.05, Math.min(ZOOM_MIN_FLOOR, fitScale * 0.5));
}

export function clampScale(scale: number, fitScale: number): number {
  return Math.min(ZOOM_MAX, Math.max(minZoomScale(fitScale), scale));
}

export function effectiveScale(state: ImageZoomState, fitScale: number): number {
  return state.mode === 'fit' ? fitScale : clampScale(state.scale, fitScale);
}

/**
 * Keeps the image centered along any axis where it fits inside the viewport, and prevents dragging
 * the edges completely out of view along axes where it overflows.
 */
export function clampPan(
  panX: number,
  panY: number,
  viewport: RectSize,
  natural: RectSize,
  scale: number,
): { panX: number; panY: number } {
  const scaledW = natural.width * scale;
  const scaledH = natural.height * scale;
  const maxPanX = Math.max(0, (scaledW - viewport.width) / 2);
  const maxPanY = Math.max(0, (scaledH - viewport.height) / 2);
  return {
    panX: maxPanX === 0 ? 0 : Math.min(maxPanX, Math.max(-maxPanX, panX)),
    panY: maxPanY === 0 ? 0 : Math.min(maxPanY, Math.max(-maxPanY, panY)),
  };
}

export function canPan(viewport: RectSize, natural: RectSize, scale: number): boolean {
  return natural.width * scale > viewport.width + 1 || natural.height * scale > viewport.height + 1;
}

/**
 * Zooms to `targetScale` while holding the image pixel under `(pointerX, pointerY)` (relative to
 * the viewport's top-left corner) pinned at that same screen coordinate.
 */
export function zoomAroundPoint(
  state: ImageZoomState,
  targetScale: number,
  pointerX: number,
  pointerY: number,
  viewport: RectSize,
  natural: RectSize,
  fitScale: number,
): ImageZoomState {
  const current = effectiveScale(state, fitScale);
  const next = clampScale(targetScale, fitScale);
  if (current <= 0) {
    return { mode: 'custom', scale: next, panX: 0, panY: 0 };
  }
  const offsetX = pointerX - viewport.width / 2;
  const offsetY = pointerY - viewport.height / 2;
  const ratio = next / current;
  const rawPanX = offsetX - (offsetX - state.panX) * ratio;
  const rawPanY = offsetY - (offsetY - state.panY) * ratio;
  const clamped = clampPan(rawPanX, rawPanY, viewport, natural, next);
  return { mode: 'custom', scale: next, panX: clamped.panX, panY: clamped.panY };
}

export function stepZoom(currentScale: number, direction: 'in' | 'out', fitScale: number): number {
  const eps = 0.015;
  if (direction === 'in') {
    const next = ZOOM_STEPS.find((step) => step > currentScale + eps);
    return clampScale(next ?? ZOOM_MAX, fitScale);
  }
  for (let i = ZOOM_STEPS.length - 1; i >= 0; i -= 1) {
    if (ZOOM_STEPS[i] < currentScale - eps) return clampScale(ZOOM_STEPS[i], fitScale);
  }
  return minZoomScale(fitScale);
}

/** Smooth multiplicative wheel zoom: positive deltaY zooms out, negative zooms in. */
export function wheelZoomScale(currentScale: number, deltaY: number, fitScale: number): number {
  const clampedDelta = Math.max(-240, Math.min(240, deltaY));
  const factor = Math.exp(-clampedDelta * 0.0022);
  return clampScale(currentScale * factor, fitScale);
}

/**
 * Double-click toggles between Fit and detail inspection: if the image is currently fitted or
 * zoomed out, zoom into at least 100% (or 2x the fit scale, whichever gives real detail magnification);
 * otherwise return cleanly to Fit.
 */
export function doubleClickZoomTarget(
  state: ImageZoomState,
  fitScale: number,
): { mode: 'fit' } | { mode: 'custom'; scale: number } {
  const current = effectiveScale(state, fitScale);
  if (state.mode === 'fit' || current <= fitScale * 1.05) {
    const detail = Math.max(1, Math.min(ZOOM_MAX, fitScale * 2));
    // If the image already fits near 100%, magnify to 200% so double-click still zooms in cleanly.
    const target = detail <= current * 1.1 ? Math.min(ZOOM_MAX, current * 2) : detail;
    return { mode: 'custom', scale: clampScale(target, fitScale) };
  }
  return { mode: 'fit' };
}

export function formatZoomPercent(scale: number): string {
  return `${Math.max(1, Math.round(scale * 100))}%`;
}

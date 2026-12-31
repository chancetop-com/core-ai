import { test } from 'node:test';
import assert from 'node:assert/strict';
import imageZoom from '../dist/test/imageZoom.js';

const {
  ZOOM_MAX,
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
} = imageZoom;

test('computeFitScale scales large images to fit inside padding and never upscales tiny images', () => {
  assert.equal(computeFitScale({ width: 800, height: 600 }, { width: 1600, height: 1200 }, 0), 0.5);
  assert.equal(computeFitScale({ width: 800, height: 600 }, { width: 1600, height: 600 }, 0), 0.5);
  assert.equal(computeFitScale({ width: 800, height: 600 }, { width: 64, height: 64 }, 32), 1);
  assert.equal(computeFitScale({ width: 500, height: 500 }, { width: 1000, height: 1000 }, 50), 0.4);
});

test('stepZoom moves cleanly along zoom steps up to ZOOM_MAX and down to minimum', () => {
  assert.equal(stepZoom(0.5, 'in', 0.5), 0.75);
  assert.equal(stepZoom(1, 'in', 0.5), 1.25);
  assert.equal(stepZoom(6, 'in', 0.5), 8);
  assert.equal(stepZoom(ZOOM_MAX, 'in', 0.5), ZOOM_MAX);
  assert.equal(stepZoom(2, 'out', 0.5), 1.5);
  assert.equal(stepZoom(1, 'out', 0.5), 0.75);
  assert.ok(stepZoom(0.25, 'out', 0.5) < 0.25);
});

test('wheelZoomScale zooms in on negative deltaY and out on positive deltaY within bounds', () => {
  const zoomedIn = wheelZoomScale(1, -120, 0.5);
  const zoomedOut = wheelZoomScale(1, 120, 0.5);
  assert.ok(zoomedIn > 1 && zoomedIn <= ZOOM_MAX);
  assert.ok(zoomedOut < 1 && zoomedOut >= 0.1);
  assert.equal(wheelZoomScale(ZOOM_MAX, -500, 0.5), ZOOM_MAX);
});

test('zoomAroundPoint keeps the image pixel under the pointer anchored on screen', () => {
  const viewport = { width: 800, height: 600 };
  const natural = { width: 1600, height: 1200 };
  const fitScale = 0.5;
  const start = initialZoomState();
  // Pointer sits 100px right and 50px below the center -> image point (200, 100) from image center.
  const pointerX = 500;
  const pointerY = 350;
  const next = zoomAroundPoint(start, 2, pointerX, pointerY, viewport, natural, fitScale);
  assert.equal(next.mode, 'custom');
  assert.equal(next.scale, 2);
  // At 2x scale, image point (200, 100) renders at screen center + (200*2 + panX, 100*2 + panY),
  // which must still land at (offsetX = 100, offsetY = 50) -> panX = -300, panY = -150.
  assert.ok(Math.abs(next.panX - (-300)) < 0.001);
  assert.ok(Math.abs(next.panY - (-150)) < 0.001);
});

test('clampPan centers axes that fit and bounds axes that overflow', () => {
  const viewport = { width: 600, height: 400 };
  const natural = { width: 1000, height: 500 };
  assert.deepEqual(clampPan(200, -150, viewport, natural, 0.5), { panX: 0, panY: 0 });
  assert.equal(canPan(viewport, natural, 0.5), false);
  // At 1x: width 1000 overflows 600 by 400 -> maxPanX = 200; height 500 overflows 400 by 100 -> maxPanY = 50.
  assert.deepEqual(clampPan(500, -200, viewport, natural, 1), { panX: 200, panY: -50 });
  assert.equal(canPan(viewport, natural, 1), true);
});

test('doubleClickZoomTarget zooms in from Fit and returns to Fit when already zoomed', () => {
  const fitState = initialZoomState();
  const targetForLarge = doubleClickZoomTarget(fitState, 0.4);
  assert.equal(targetForLarge.mode, 'custom');
  assert.ok(targetForLarge.scale >= 1);

  const targetForSmall = doubleClickZoomTarget(fitState, 1);
  assert.equal(targetForSmall.mode, 'custom');
  assert.equal(targetForSmall.scale, 2);

  const reset = doubleClickZoomTarget({ mode: 'custom', scale: 2, panX: 10, panY: 20 }, 0.4);
  assert.deepEqual(reset, { mode: 'fit' });
  assert.equal(effectiveScale(fitState, 0.4), 0.4);
  assert.equal(formatZoomPercent(0.424), '42%');
  assert.equal(formatZoomPercent(2), '200%');
});

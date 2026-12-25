import { test } from 'node:test';
import assert from 'node:assert/strict';
import sidebarPolicy from '../dist/test/sidebarPolicy.js';

const {
  AUTO_RESTORE_HYSTERESIS_PX,
  MIN_CONTENT_PLUS_DOCK_WIDTH,
  resolveSidebarLayout,
} = sidebarPolicy;

test('wide window keeps sidebar open when right dock opens', () => {
  const result = resolveSidebarLayout({
    userPrefCollapsed: false,
    dockOverride: null,
    dockVisible: true,
    windowWidth: 1280,
    sidebarWidth: 256,
    wasAutoCollapsed: false,
  });
  assert.deepEqual(result, { collapsed: false, autoCollapsed: false });
});

test('narrow window auto-collapses sidebar when dock opens and restores with hysteresis', () => {
  const narrow = resolveSidebarLayout({
    userPrefCollapsed: false,
    dockOverride: null,
    dockVisible: true,
    windowWidth: 980,
    sidebarWidth: 256,
    wasAutoCollapsed: false,
  });
  assert.deepEqual(narrow, { collapsed: true, autoCollapsed: true });

  // Inside the 24px hysteresis band, stay collapsed to prevent flicker while dragging window edge.
  const band = resolveSidebarLayout({
    userPrefCollapsed: false,
    dockOverride: null,
    dockVisible: true,
    windowWidth: 256 + MIN_CONTENT_PLUS_DOCK_WIDTH + AUTO_RESTORE_HYSTERESIS_PX - 4,
    sidebarWidth: 256,
    wasAutoCollapsed: true,
  });
  assert.deepEqual(band, { collapsed: true, autoCollapsed: true });

  // Past hysteresis, automatically restore.
  const wideAgain = resolveSidebarLayout({
    userPrefCollapsed: false,
    dockOverride: null,
    dockVisible: true,
    windowWidth: 256 + MIN_CONTENT_PLUS_DOCK_WIDTH + AUTO_RESTORE_HYSTERESIS_PX + 2,
    sidebarWidth: 256,
    wasAutoCollapsed: true,
  });
  assert.deepEqual(wideAgain, { collapsed: false, autoCollapsed: false });
});

test('hiding dock (e.g. switching to Cloud or closing dock) restores an auto-collapsed sidebar', () => {
  const result = resolveSidebarLayout({
    userPrefCollapsed: false,
    dockOverride: null,
    dockVisible: false,
    windowWidth: 960,
    sidebarWidth: 256,
    wasAutoCollapsed: true,
  });
  assert.deepEqual(result, { collapsed: false, autoCollapsed: false });
});

test('manual expand override keeps sidebar open even in narrow window until cleared', () => {
  const result = resolveSidebarLayout({
    userPrefCollapsed: false,
    dockOverride: 'expanded',
    dockVisible: true,
    windowWidth: 960,
    sidebarWidth: 256,
    wasAutoCollapsed: true,
  });
  assert.deepEqual(result, { collapsed: false, autoCollapsed: false });
});

test('explicit user collapse preference stays collapsed regardless of dock visibility', () => {
  const result = resolveSidebarLayout({
    userPrefCollapsed: true,
    dockOverride: null,
    dockVisible: false,
    windowWidth: 1600,
    sidebarWidth: 256,
    wasAutoCollapsed: false,
  });
  assert.deepEqual(result, { collapsed: true, autoCollapsed: false });
});

test('dockOverride only applies while dock is visible and resumes when returning from Cloud/Settings', () => {
  const away = resolveSidebarLayout({
    userPrefCollapsed: true,
    dockOverride: 'expanded',
    dockVisible: false,
    windowWidth: 960,
    sidebarWidth: 256,
    wasAutoCollapsed: false,
  });
  assert.deepEqual(away, { collapsed: true, autoCollapsed: false });

  const back = resolveSidebarLayout({
    userPrefCollapsed: false,
    dockOverride: 'expanded',
    dockVisible: true,
    windowWidth: 960,
    sidebarWidth: 256,
    wasAutoCollapsed: false,
  });
  assert.deepEqual(back, { collapsed: false, autoCollapsed: false });
});

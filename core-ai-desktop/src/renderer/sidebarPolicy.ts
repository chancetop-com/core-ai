/**
 * Pure layout policy deciding when the left sidebar should collapse.
 *
 * Separates the user's persisted collapse preference from narrow-window auto-collapse so opening
 * the right dock on a normal/wide desktop never makes the sidebar vanish unexpectedly, switching
 * to Cloud or another page immediately restores it, and manual overrides during a narrow dock
 * session stick until the dock closes.
 */
export const MIN_CONTENT_PLUS_DOCK_WIDTH = 760;
export const AUTO_RESTORE_HYSTERESIS_PX = 24;

export interface SidebarLayoutInput {
  userPrefCollapsed: boolean;
  dockOverride: 'expanded' | 'collapsed' | null;
  dockVisible: boolean;
  windowWidth: number;
  sidebarWidth: number;
  wasAutoCollapsed: boolean;
}

export interface SidebarLayoutResult {
  collapsed: boolean;
  autoCollapsed: boolean;
}

export function resolveSidebarLayout(input: SidebarLayoutInput): SidebarLayoutResult {
  if (!input.dockVisible) {
    return { collapsed: input.userPrefCollapsed, autoCollapsed: false };
  }
  if (input.dockOverride === 'expanded') {
    return { collapsed: false, autoCollapsed: false };
  }
  if (input.dockOverride === 'collapsed') {
    return { collapsed: true, autoCollapsed: false };
  }
  if (input.userPrefCollapsed) {
    return { collapsed: true, autoCollapsed: false };
  }
  const available = input.windowWidth - input.sidebarWidth;
  const threshold = input.wasAutoCollapsed
    ? MIN_CONTENT_PLUS_DOCK_WIDTH + AUTO_RESTORE_HYSTERESIS_PX
    : MIN_CONTENT_PLUS_DOCK_WIDTH;
  const shouldAutoCollapse = available < threshold;
  return { collapsed: shouldAutoCollapse, autoCollapsed: shouldAutoCollapse };
}

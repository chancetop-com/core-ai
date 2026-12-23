// Streaming panels — the Thinking panel's numbered blocks and the Tool use panel's rows — keep their
// own scroll container and follow the newest content only while the reader is already at the bottom.
// Whether the reader is following must be decided BEFORE the new content lands: a new block's header
// and divider alone can be taller than the follow threshold, so measuring after the append mistakes
// a reader who was at the bottom for one who had scrolled away, and the new block never scrolls into
// view.

export const PANEL_FOLLOW_THRESHOLD_PX = 24;

export function isPanelAtBottom(panel: HTMLElement): boolean {
  return panel.scrollHeight - panel.scrollTop - panel.clientHeight < PANEL_FOLLOW_THRESHOLD_PX;
}

/**
 * Runs a content append against a scroll panel. A reader who was at the bottom before the append
 * stays pinned to the new bottom; a reader who had scrolled up to re-read earlier content is left
 * where they were.
 */
export function appendFollowing(panel: HTMLElement, append: () => void): boolean {
  const follow = isPanelAtBottom(panel);
  append();
  if (follow) panel.scrollTop = panel.scrollHeight;
  return follow;
}

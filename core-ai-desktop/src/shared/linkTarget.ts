/** Where a link in a chat opens: the Browser tab of the side panel, or the system's default browser. */
export type LinkTarget = 'panel' | 'system';

export function normalizeLinkTarget(value: unknown): LinkTarget {
  return value === 'system' ? 'system' : 'panel';
}

export interface ChatLinkClick {
  preferred: LinkTarget;
  /** The side panel belongs to the local chat page; Cloud chats have none. */
  panelAvailable: boolean;
  /** ⌘ or Ctrl was held. */
  modifier: boolean;
}

export function chatLinkTargetFor(click: ChatLinkClick): LinkTarget {
  return click.panelAvailable && !click.modifier ? click.preferred : 'system';
}

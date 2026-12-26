// The tools of the right side pane: what the launcher lists, their shortcuts, and which key presses
// belong to the app while a terminal has the keyboard.

export type PanelTool = 'changes' | 'browser' | 'files' | 'terminal';

export interface PanelToolSpec {
  tool: PanelTool;
  label: string;
  icon: 'changes' | 'globe' | 'folder' | 'terminal';
  keywords: string;
  key: string;
  shift: boolean;
}

export const PANEL_TOOLS: readonly PanelToolSpec[] = [
  { tool: 'changes', label: 'Changes', icon: 'changes', keywords: 'changes diff git edits modified review', key: 'd', shift: true },
  { tool: 'browser', label: 'Browser', icon: 'globe', keywords: 'browser web url preview', key: 'b', shift: true },
  { tool: 'files', label: 'Files', icon: 'folder', keywords: 'files folder tree explorer source code', key: 'f', shift: true },
  { tool: 'terminal', label: 'Terminal', icon: 'terminal', keywords: 'terminal shell console command line', key: 'j', shift: false },
];

export type KeyPress = Pick<KeyboardEvent, 'key' | 'metaKey' | 'ctrlKey' | 'altKey' | 'shiftKey'>;

export function toolShortcut(spec: PanelToolSpec, isMac: boolean): string {
  const key = spec.key.toUpperCase();
  return isMac ? `${spec.shift ? '⇧' : ''}⌘${key}` : `Ctrl+${spec.shift ? 'Shift+' : ''}${key}`;
}

/**
 * Whether a key press may be an app shortcut. In a terminal the control key belongs to the shell
 * (Ctrl+K, Ctrl+N and Ctrl+B edit the line), so only ⌘ counts there, or Ctrl+Shift where there is no ⌘.
 */
export function isAppChord(event: KeyPress, isMac: boolean, inTerminal: boolean): boolean {
  if (!inTerminal) return event.metaKey || event.ctrlKey;
  if (isMac) return event.metaKey;
  return event.ctrlKey && !event.altKey && (event.shiftKey || matchKey(event, 'terminal'));
}

export function matchPanelTool(event: KeyPress): PanelTool | null {
  if (!(event.metaKey || event.ctrlKey) || event.altKey) return null;
  return PANEL_TOOLS.find((spec) => matchKey(event, spec.tool))?.tool ?? null;
}

function matchKey(event: KeyPress, tool: PanelTool): boolean {
  const spec = PANEL_TOOLS.find((entry) => entry.tool === tool);
  return spec !== undefined && event.key.toLowerCase() === spec.key && event.shiftKey === spec.shift;
}

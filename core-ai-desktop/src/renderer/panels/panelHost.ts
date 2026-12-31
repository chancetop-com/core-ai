// What the Changes, Files and Terminal panels need from the app around them.
import type { GitChangedFile, GitChanges, GitFileDiff } from '../../shared/gitChanges';
import type { TerminalData, TerminalExit, TerminalStartRequest, TerminalStartResult } from '../../shared/terminal';
import type { DirectoryListing, FilePreview, FileSearchResult } from '../../shared/workspaceFiles';
import { createEl } from '../chat/transcriptView';
import type { TranscriptPage } from '../transcript/records';

export interface PanelBridge {
  gitChanges(workspace: string): Promise<GitChanges>;
  gitDiff(workspace: string, file: Pick<GitChangedFile, 'path' | 'oldPath' | 'status'>): Promise<GitFileDiff>;
  filesList(workspace: string, directory: string): Promise<DirectoryListing>;
  filesRead(workspace: string, file: string): Promise<FilePreview>;
  filesSearch(workspace: string, query: string): Promise<FileSearchResult>;
  terminalStart(request: TerminalStartRequest): Promise<TerminalStartResult>;
  terminalWrite(id: string, data: string): void;
  terminalResize(id: string, cols: number, rows: number): void;
  terminalAck(id: string, length: number): void;
  terminalKill(id: string): void;
  onTerminalData(callback: (event: TerminalData) => void): () => void;
  onTerminalExit(callback: (event: TerminalExit) => void): () => void;
  copyPath(workspace: string, path: string): Promise<string | null>;
  revealPath(workspace: string, path: string): Promise<void>;
}

export type PanelIcon = 'arrow-left' | 'changes' | 'check' | 'chevron-right' | 'compose' | 'copy' | 'file' | 'folder' | 'image' | 'refresh' | 'search' | 'arrow-up-right';

export interface PanelHost {
  bridge: PanelBridge;
  icon(name: PanelIcon): SVGElement;
  toast(text: string, kind?: string): void;
  records(sessionId: string, params: Record<string, unknown>): Promise<TranscriptPage>;
  payload(sessionId: string, params: Record<string, unknown>): Promise<{ text?: string }>;
  /** Highlighted, escaped HTML, or null when the language is not known. */
  highlight(code: string, path: string): string | null;
  renderMarkdown(body: HTMLElement, text: string): void;
  renderImageViewer?(options: { src: string; name: string; workspace: string; relativePath: string }): { root: HTMLElement; destroy(): void };
  mentionFile(path: string): void;
  openFile(path: string): void;
  trustWorkspace(): void;
}

export interface PanelContext {
  workspace: string | null;
  sessionId: string | null;
  restricted: boolean;
}

export function iconButton(host: PanelHost, icon: PanelIcon, label: string, onClick: () => void): HTMLButtonElement {
  const button = createEl('button', 'panel-icon-btn') as HTMLButtonElement;
  button.type = 'button';
  button.title = label;
  button.setAttribute('aria-label', label);
  button.append(host.icon(icon));
  button.onclick = (event) => {
    event.stopPropagation();
    onClick();
  };
  return button;
}

export interface PanelMessage {
  title: string;
  detail?: string;
  action?: { label: string; run(): void };
}

export function messageView(message: PanelMessage): HTMLElement {
  const root = createEl('div', 'panel-message');
  root.append(createEl('div', 'panel-message-title', message.title));
  if (message.detail) root.append(createEl('div', 'panel-message-detail', message.detail));
  if (message.action) {
    const button = createEl('button', 'btn small', message.action.label) as HTMLButtonElement;
    button.type = 'button';
    button.onclick = message.action.run;
    root.append(button);
  }
  return root;
}

/** Runs a task once at a time; asking again meanwhile runs it one more time afterwards. */
export function coalesced(task: () => Promise<void>): () => Promise<void> {
  let current: Promise<void> | null = null;
  let again = false;
  const run = async (): Promise<void> => {
    do {
      again = false;
      await task();
    } while (again);
  };
  return () => {
    if (current) again = true;
    else current = run().finally(() => { current = null; });
    return current;
  };
}

export async function copyFilePath(host: PanelHost, workspace: string, path: string): Promise<void> {
  if (await host.bridge.copyPath(workspace, path)) host.toast('Path copied');
  else host.toast('Could not copy the path', 'error');
}

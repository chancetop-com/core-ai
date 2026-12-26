// Holds the Changes, Files and Terminal panels and shows the one the side pane has selected. They are
// created once and outlive the chat view around them, which is rebuilt when the workspace changes.
import type { DockKind } from '../sessionSurfaces';
import { terminalIdOf } from '../sessionSurfaces';
import { ChangesPane } from './changesPane';
import { FilesPane } from './filesPane';
import type { PanelContext, PanelHost } from './panelHost';
import { TerminalPane } from './terminalPane';

export class PanelDock {
  private readonly changes: ChangesPane;
  private readonly files: FilesPane;
  private readonly terminal: TerminalPane;

  constructor(host: PanelHost, isMac: boolean) {
    this.changes = new ChangesPane(host);
    this.files = new FilesPane(host);
    this.terminal = new TerminalPane(host, isMac);
  }

  get roots(): HTMLElement[] {
    return [this.changes.root, this.files.root, this.terminal.root];
  }

  show(dock: DockKind, context: PanelContext): void {
    if (dock === 'changes') this.changes.show(context);
    else this.changes.hide();
    if (dock === 'files') this.files.show(context);
    else this.files.hide();
    const terminal = terminalIdOf(dock);
    if (terminal !== null && context.workspace) this.terminal.show(terminal, context.workspace);
    else this.terminal.hide();
  }

  openFile(path: string): void {
    void this.files.open(path);
  }

  focusTerminal(): void {
    this.terminal.focus();
  }

  closeTerminals(ids: string[]): void {
    for (const id of ids) this.terminal.close(id);
  }

  onRecord(sessionId: string | null, seq: number, kind: string): void {
    this.changes.onRecord(sessionId, seq, kind);
    if (kind === 'tool_result' || kind === 'turn_complete') this.files.invalidate();
  }

  /** The user came back to the app and may have changed files elsewhere. */
  onFocus(): void {
    this.changes.invalidate();
    this.files.invalidate();
  }

  onEngineReplaced(): void {
    this.changes.onEngineReplaced();
  }
}

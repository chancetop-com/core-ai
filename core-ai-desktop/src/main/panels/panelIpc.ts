// IPC for the Changes, Files and Terminal panels. Only the app window may call it, and only for
// folders the user has opened.
import { ipcMain, type BrowserWindow, type IpcMainEvent, type IpcMainInvokeEvent } from 'electron';
import type { GitChangedFile, GitChanges, GitFileDiff } from '../../shared/gitChanges';
import type { TerminalStartRequest, TerminalStartResult } from '../../shared/terminal';
import type { DirectoryListing, FilePreview, FileSearchResult } from '../../shared/workspaceFiles';
import { GitChangesReader } from './GitChanges';
import { TerminalService } from './TerminalService';
import { WorkspaceFiles } from './WorkspaceFiles';

export interface PanelIpcOptions {
  isAppWindow(event: IpcMainInvokeEvent | IpcMainEvent): boolean;
  isKnownWorkspace(workspace: string): boolean;
  /** Repository settings can name programs for git to run, so a restricted folder gets no git. */
  isRestricted(workspace: string): boolean;
  send(channel: string, payload: unknown): void;
}

const DENIED = 'Only available for folders opened in this window.';

export class PanelIpc {
  private readonly git = new GitChangesReader();
  private readonly files: WorkspaceFiles;
  private readonly terminals: TerminalService;

  constructor(private readonly options: PanelIpcOptions) {
    this.files = new WorkspaceFiles(async (workspace) => (options.isRestricted(workspace) ? null : this.git.files(workspace)));
    this.terminals = new TerminalService({
      data: (event) => options.send('terminal:data', event),
      exit: (event) => options.send('terminal:exit', event),
    });
  }

  register(): void {
    const { isAppWindow, isRestricted } = this.options;
    ipcMain.handle('git:changes', async (event, workspace: string): Promise<GitChanges> => {
      if (!this.allowed(event, workspace)) return { available: false, reason: 'failed', detail: DENIED };
      if (isRestricted(workspace)) return { available: false, reason: 'restricted' };
      return this.git.list(workspace);
    });
    ipcMain.handle('git:diff', async (event, workspace: string, file: unknown): Promise<GitFileDiff> => {
      if (!this.allowed(event, workspace) || isRestricted(workspace) || !isChangedFile(file)) return { kind: 'unavailable', detail: DENIED };
      return this.git.diff(workspace, file);
    });
    ipcMain.handle('files:list', async (event, workspace: string, directory: string): Promise<DirectoryListing> =>
      this.allowed(event, workspace) ? this.files.list(workspace, String(directory ?? '')) : { ok: false, error: DENIED });
    ipcMain.handle('files:read', async (event, workspace: string, file: string): Promise<FilePreview> =>
      this.allowed(event, workspace) ? this.files.read(workspace, String(file ?? '')) : { kind: 'missing', detail: DENIED });
    ipcMain.handle('files:search', async (event, workspace: string, query: string): Promise<FileSearchResult> =>
      this.allowed(event, workspace) ? this.files.search(workspace, String(query ?? '')) : { paths: [], truncated: false });
    ipcMain.handle('terminal:start', (event, request: TerminalStartRequest): TerminalStartResult => {
      if (typeof request?.id !== 'string' || !request.id || !this.allowed(event, request.workspace)) return { ok: false, error: DENIED };
      return this.terminals.start(request);
    });
    ipcMain.on('terminal:write', (event, id: string, data: string) => {
      if (isAppWindow(event) && typeof data === 'string') this.terminals.write(id, data);
    });
    ipcMain.on('terminal:resize', (event, id: string, cols: number, rows: number) => {
      if (isAppWindow(event)) this.terminals.resize(id, cols, rows);
    });
    ipcMain.on('terminal:ack', (event, id: string, length: number) => {
      if (isAppWindow(event) && typeof length === 'number') this.terminals.acknowledge(id, length);
    });
    ipcMain.on('terminal:kill', (event, id: string) => {
      if (isAppWindow(event)) this.terminals.kill(id);
    });
  }

  /** A reloaded, crashed or closed window has no tabs left to reach its shells through. */
  attachWindow(window: BrowserWindow): void {
    window.webContents.on('did-start-navigation', (details) => {
      if (details.isMainFrame && !details.isSameDocument) this.shutdown();
    });
    window.webContents.on('render-process-gone', () => this.shutdown());
    window.on('closed', () => this.shutdown());
  }

  shutdown(): void {
    this.terminals.killAll();
  }

  private allowed(event: IpcMainInvokeEvent, workspace: string): boolean {
    return this.options.isAppWindow(event) && this.options.isKnownWorkspace(workspace);
  }
}

function isChangedFile(value: unknown): value is Pick<GitChangedFile, 'path' | 'oldPath' | 'status'> {
  const file = value as Partial<GitChangedFile> | null;
  return typeof file?.path === 'string' && file.path !== ''
    && (file.oldPath === null || typeof file.oldPath === 'string') && typeof file.status === 'string';
}

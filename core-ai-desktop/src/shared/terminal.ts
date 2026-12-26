// Messages between the Terminal panel and the shells the main process runs for it.

export interface TerminalStartRequest {
  /** Chosen by the renderer, so output can be routed before the start call returns. */
  id: string;
  workspace: string;
  cols: number;
  rows: number;
}

export type TerminalStartResult = { ok: true; shell: string } | { ok: false; error: string };

export interface TerminalData {
  id: string;
  data: string;
}

export interface TerminalExit {
  id: string;
  exitCode: number;
}

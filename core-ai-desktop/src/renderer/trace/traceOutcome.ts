// What a tool call's result means. The engine writes four statuses and folds every kind of
// non-success into `failure`; local shell commands even report `success` for a non-zero exit. The
// distinctions a reader of a trace needs therefore come from the engine's fixed result prefixes.

export type TraceStatus = 'running' | 'success' | 'failed' | 'cancelled' | 'denied' | 'background' | 'unknown';

export interface TraceOutcome {
  status: TraceStatus;
  /** Short qualifier shown beside the row: `exit 2`, `timed out`, `skipped`. */
  note: string | null;
}

const SHELL_TOOL = 'run_bash_command';

/** Tools that read the state of a task another call launched. Their results name that task as well. */
const STATUS_TOOLS = new Set(['get_video_status', 'async_task_output']);

export function launchesTask(name: string): boolean {
  return !STATUS_TOOLS.has(name);
}

/**
 * A result too long for the model is replaced by a `[Tool result truncated]` digest before it is
 * recorded. The output's first line then follows the first directory entry (`L1-87 (~2.0k tokens): `)
 * or, when the full output was not kept, the HEAD marker.
 */
const DIGEST = '[Tool result truncated]';
const DIGEST_START = /\n(?:L1(?:-\d+)? \(~[^)\n]*\): |=== HEAD \(first \d+ tokens\) ===\n)/;

function openingText(result: string | undefined): string {
  const text = result ?? '';
  const start = text.startsWith(DIGEST) ? DIGEST_START.exec(text) : null;
  return text.slice(start ? start.index + start[0].length : 0).slice(0, 400);
}

export function toolOutcome(name: string, status: string, result: string | undefined): TraceOutcome {
  const head = openingText(result);
  switch (status) {
    case 'success':
    case 'ok':
      return name === SHELL_TOOL ? shellOutcome(head) : { status: 'success', note: null };
    case 'pending':
      // The check itself is done; it is the task it asked about that is not.
      if (!launchesTask(name)) return { status: 'success', note: 'still running' };
      return { status: 'background', note: 'background' };
    case 'async_launched':
      return { status: 'background', note: 'background' };
    case 'unknown':
      return { status: 'unknown', note: null };
    default:
      return /fail|error|timeout|denied/i.test(status) ? failureOutcome(head) : { status: 'unknown', note: status || null };
  }
}

function shellOutcome(head: string): TraceOutcome {
  const exit = /^Command exited with code (-?\d+)/.exec(head);
  if (exit) return { status: 'failed', note: `exit ${exit[1]}` };
  if (head.startsWith('Command timed out after')) return { status: 'failed', note: 'timed out' };
  if (head.startsWith('Command cancelled')) return { status: 'cancelled', note: 'cancelled' };
  if (/^(Command IO error|Command execution failed|Error: workspace)/.test(head)) return { status: 'failed', note: null };
  return { status: 'success', note: null };
}

function failureOutcome(head: string): TraceOutcome {
  if (/^(tool call cancelled|cancelled:|(tool call )?interrupted)/i.test(head)) return { status: 'cancelled', note: 'cancelled' };
  if (head.startsWith('The session was closed while this call was running')) return { status: 'cancelled', note: 'outcome unknown' };
  if (head.startsWith('denied:')) return { status: 'denied', note: 'denied' };
  if (head.startsWith('Skipped:')) return { status: 'cancelled', note: 'skipped' };
  if (/^(tool )?.{0,80}timed out/i.test(head)) return { status: 'failed', note: 'timed out' };
  return { status: 'failed', note: null };
}

/** A call that never got a result: still executing, refused, or cut off when its turn ended. */
export function openCallOutcome(turnRunning: boolean, decision: string | null, awaitingApproval: boolean): TraceOutcome {
  if (decision?.startsWith('DENY')) return { status: 'denied', note: 'denied' };
  if (turnRunning) return { status: 'running', note: awaitingApproval ? 'needs approval' : null };
  return awaitingApproval ? { status: 'cancelled', note: 'not approved' } : { status: 'cancelled', note: 'no result' };
}

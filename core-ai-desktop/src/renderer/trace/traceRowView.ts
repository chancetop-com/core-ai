// One line of the trajectory list. Rows are a fixed height and keyed by id, so a live trace patches
// the lines that changed and leaves the one under the pointer alone.
import { createEl } from '../chat/transcriptView';
import { formatDuration, plural } from './traceFormat';
import { badgeTone } from './traceDetail';
import type { TraceRow } from './traceRows';

export const ROW_HEIGHT = 32;

const BADGE: Record<TraceRow['kind'], string> = {
  user: 'USER', context: 'CONTEXT', assistant: 'ASSISTANT', tool: 'TOOL', subtool: 'SUBTOOL', error: 'ERROR',
};

export interface RowState {
  index: number;
  total: number;
  top: number;
  selected: boolean;
  folded: boolean;
  /** Folding is suspended while searching, so the control would do nothing. */
  foldable: boolean;
  now: number;
}

/** Everything that needs new markup; what `syncRow` can update on the existing node is left out. */
export function rowSignature(row: TraceRow, state: RowState): string {
  return [state.folded, state.foldable, row.kind, row.status, row.title, row.summary, row.output, row.childCount, row.depth, row.muted].join('\u0001');
}

export function rowView(row: TraceRow, state: RowState): HTMLElement {
  const node = createEl('div', 'trace-row');
  node.id = rowDomId(row.id);
  node.dataset.rowId = row.id;
  node.setAttribute('role', 'option');
  node.classList.toggle('starts-turn', row.startsTurn);
  node.classList.toggle('starts-step', row.startsStep);
  node.classList.toggle('muted', row.muted);

  const rail = createEl('span', 'trace-rail');
  if (row.folds && state.foldable) {
    const chevron = createEl('button', 'trace-chevron') as HTMLButtonElement;
    chevron.type = 'button';
    chevron.tabIndex = -1;
    chevron.setAttribute('aria-label', state.folded ? 'Expand' : 'Collapse');
    chevron.classList.toggle('folded', state.folded);
    rail.append(chevron);
  } else if (row.startsStep) {
    rail.append(createEl('span', 'trace-dot'));
  }
  const badge = createEl('span', `trace-badge ${badgeTone(row)}`, BADGE[row.kind]);
  const main = createEl('span', 'trace-main');
  if (row.depth > 1) main.style.paddingLeft = `${(row.depth - 1) * 14}px`;
  if (row.title) main.append(createEl('span', row.lane === 'tools' ? 'trace-name' : 'trace-label', row.title));
  main.append(createEl('span', 'trace-summary', row.summary));
  if (state.folded && state.foldable) main.append(createEl('span', 'trace-hidden-count', foldedText(row)));
  node.append(rail, badge, main);
  if (row.lane === 'tools') {
    const output = createEl('span', 'trace-output');
    if (row.output) output.append(createEl('span', 'trace-arrow', '→'), document.createTextNode(row.output));
    node.append(output);
  }
  node.append(createEl('span', 'trace-meta'));
  syncRow(node, row, state);
  return node;
}

/** Position, selection and elapsed time change far more often than a row does. */
export function syncRow(node: HTMLElement, row: TraceRow, state: RowState): void {
  node.style.top = `${state.top}px`;
  node.classList.toggle('selected', state.selected);
  node.setAttribute('aria-selected', String(state.selected));
  node.setAttribute('aria-posinset', String(state.index + 1));
  node.setAttribute('aria-setsize', String(state.total));
  const meta = node.lastElementChild as HTMLElement;
  const tone = `trace-meta ${row.startsTurn ? row.turn.status : row.status}`;
  const text = metaText(row, state.now);
  if (meta.className !== tone) meta.className = tone;
  if (meta.textContent !== text) meta.textContent = text;
}

export function rowDomId(id: string): string {
  return `trace-row-${id.replace(/[^\w-]/g, '_')}`;
}

function foldedText(row: TraceRow): string {
  if (row.folds === 'turns') return plural(row.childCount, 'step');
  return plural(row.childCount, row.folds === 'calls' ? 'call' : 'nested call');
}

/** Outcome first when it is not a plain success, then how long it took. */
function metaText(row: TraceRow, now: number): string {
  if (row.startsTurn) {
    const { turn } = row;
    if (turn.status === 'running') return turn.span ? formatDuration(now - turn.span.start) : 'running';
    const duration = turn.durationMs === null ? '' : formatDuration(turn.durationMs);
    return turn.status === 'done' ? duration : [turn.status, duration].filter(Boolean).join(' · ');
  }
  const elapsed = row.status === 'running' && row.span ? formatDuration(now - row.span.start)
    : row.durationMs === null ? '' : formatDuration(row.durationMs);
  const outcome = row.note ?? (row.status === 'failed' && row.lane === 'tools' ? 'failed' : null);
  // Model time is inferred from the gap around a reply, so it is never shown as exact.
  const duration = row.kind === 'assistant' && row.status !== 'running' && elapsed ? `≈ ${elapsed}` : elapsed;
  return [outcome, duration].filter(Boolean).join(' · ');
}

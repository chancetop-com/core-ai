// The timeline strip: three labelled lanes over one horizontal scroller. Only cells inside the
// scrolled window are in the DOM, and the pointer is resolved by geometry, because a fast call is a
// two-pixel bar nobody can hit.
import { createEl } from '../chat/transcriptView';
import { formatDuration } from './traceFormat';
import type { TraceLane, TraceRow } from './traceRows';
import type { TimelineCell, TimelineLayout } from './traceTimeline';

const LANES: Array<[TraceLane, string]> = [['input', 'Input'], ['model', 'Model'], ['tools', 'Tools']];
const LANE_HEIGHT = 18;
const OVERSCAN_PX = 120;
const HIT_SLOP_PX = 6;
const FOLLOW_PX = 24;

export interface TimelineHost {
  rowOf(id: string): TraceRow | undefined;
  onPick(rowId: string): void;
}

export class TraceTimelineView {
  readonly root = createEl('div', 'trace-timeline');
  private readonly track = createEl('div', 'trace-track');
  private readonly canvas = createEl('div', 'trace-canvas');
  private readonly tip = createEl('div', 'trace-tip');
  private layout: TimelineLayout = { cells: [], breaks: [], width: 0 };
  private selectedId: string | null = null;
  private matching: Set<string> | null = null;
  /** Kept here because the scroller's own offset is lost whenever the pane leaves the page. */
  private follow = true;
  private offset = 0;

  constructor(private readonly host: TimelineHost) {
    const labels = createEl('div', 'trace-lanes');
    for (const [, label] of LANES) labels.append(createEl('span', undefined, label));
    this.track.append(this.canvas);
    this.tip.hidden = true;
    // The list below is the accessible form of the same steps.
    this.root.setAttribute('aria-hidden', 'true');
    this.track.tabIndex = -1;
    this.root.append(labels, this.track, this.tip);
    this.track.addEventListener('scroll', () => {
      const { scrollLeft, scrollWidth, clientWidth } = this.track;
      if (!clientWidth) return;
      this.offset = scrollLeft;
      this.follow = scrollWidth - scrollLeft - clientWidth < FOLLOW_PX;
      this.paint();
    });
    this.track.addEventListener('pointermove', (event) => this.hover(event));
    this.track.addEventListener('pointerleave', () => { this.tip.hidden = true; });
    this.track.addEventListener('click', (event) => {
      const cell = this.cellAt(event);
      if (cell) this.host.onPick(cell.rowId);
    });
  }

  get viewport(): number {
    return this.track.clientWidth;
  }

  /** Another session: its timeline opens on the newest step, wherever the last one was left. */
  reset(): void {
    this.follow = true;
    this.offset = 0;
  }

  render(layout: TimelineLayout, selectedId: string | null, matching: Set<string> | null): void {
    const { track } = this;
    this.layout = layout;
    this.selectedId = selectedId;
    this.matching = matching;
    this.canvas.style.width = `${layout.width}px`;
    track.scrollLeft = this.follow ? track.scrollWidth : this.offset;
    this.paint();
  }

  reveal(rowId: string): void {
    const cell = this.layout.cells.find((candidate) => candidate.rowId === rowId);
    if (!cell) return;
    const { track } = this;
    if (cell.x < track.scrollLeft || cell.x + cell.width > track.scrollLeft + track.clientWidth) {
      track.scrollLeft = cell.x - track.clientWidth / 2;
    }
  }

  private paint(): void {
    const from = this.track.scrollLeft - OVERSCAN_PX;
    const to = this.track.scrollLeft + this.track.clientWidth + OVERSCAN_PX;
    const nodes: HTMLElement[] = [];
    for (const x of this.layout.breaks) {
      if (x < from || x > to) continue;
      const line = createEl('span', 'trace-break');
      line.style.left = `${x}px`;
      nodes.push(line);
    }
    for (const cell of this.layout.cells) {
      if (cell.x + cell.width < from || cell.x > to) continue;
      const node = createEl('span', `trace-cell ${cell.lane} ${cell.tone}`);
      node.classList.toggle('running', cell.running);
      node.classList.toggle('selected', cell.rowId === this.selectedId);
      node.classList.toggle('dimmed', this.matching !== null && !this.matching.has(cell.rowId));
      node.style.left = `${cell.x}px`;
      node.style.width = `${cell.width}px`;
      nodes.push(node);
    }
    this.canvas.replaceChildren(...nodes);
  }

  private cellAt(event: MouseEvent): TimelineCell | null {
    const box = this.canvas.getBoundingClientRect();
    const x = event.clientX - box.left;
    const lane = LANES[Math.floor((event.clientY - box.top) / LANE_HEIGHT)]?.[0];
    let best: TimelineCell | null = null;
    let distance = HIT_SLOP_PX + 1;
    for (const cell of this.layout.cells) {
      if (cell.lane !== lane) continue;
      const away = Math.max(cell.x - x, x - cell.x - cell.width, 0);
      // Later cells sit on top, and a nested call is drawn over the call that contains it.
      if (away < distance || (away === distance && best !== null && cell.width <= best.width)) {
        best = cell;
        distance = away;
      }
    }
    return best;
  }

  private hover(event: PointerEvent): void {
    const cell = this.cellAt(event);
    const row = cell ? this.host.rowOf(cell.rowId) : undefined;
    this.track.classList.toggle('over-cell', row !== undefined);
    if (!cell || !row) {
      this.tip.hidden = true;
      return;
    }
    const facts = [cell.tone === 'waiting' ? 'waiting for approval' : row.note, barLength(cell, row)].filter(Boolean).join(' · ');
    this.tip.replaceChildren(createEl('span', 'trace-tip-title', row.title || (row.lane === 'model' ? 'Model' : 'Input')),
      createEl('span', 'trace-tip-text', row.summary.slice(0, 120)));
    if (facts) this.tip.append(createEl('span', 'trace-tip-facts', facts));
    this.tip.hidden = false;
    const box = this.root.getBoundingClientRect();
    const left = Math.min(event.clientX - box.left + 12, box.width - this.tip.offsetWidth - 8);
    this.tip.style.left = `${Math.max(8, left)}px`;
  }
}

/** A bar states its own length: one reply can own several, and an input is a moment without one. */
function barLength(cell: TimelineCell, row: TraceRow): string {
  if (cell.running) return 'running';
  const measured = row.source.type === 'call' && cell.tone !== 'waiting' ? row.durationMs : null;
  const length = measured ?? (cell.span?.end ? cell.span.end - cell.span.start : row.durationMs);
  if (!length) return '';
  return row.lane === 'model' ? `≈ ${formatDuration(length)}` : formatDuration(length);
}

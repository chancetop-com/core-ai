// The Trajectory tab: every input, model reply and tool call of one local session as a flat list
// under a three-lane timeline, with an inspector for the selected step. It lies over the chat
// transcript instead of replacing it, so the conversation keeps streaming and scrolling underneath.
import { createEl } from '../chat/transcriptView';
import type { TranscriptPage } from '../transcript/records';
import { TraceDetailView } from './traceDetail';
import { compactCount, plural } from './traceFormat';
import { buildTrace, type TraceModel } from './traceModel';
import { buildRows, emptyFold, isFolded, revealRow, searchPattern, setLevelFolded, toggleFold, visibleRows, type TraceFold, type TraceLevel, type TraceRow } from './traceRows';
import { ROW_HEIGHT, rowDomId, rowSignature, rowView, syncRow, type RowState } from './traceRowView';
import { TraceStore } from './traceStore';
import { durationLayout, sequenceLayout, type TimelineMode } from './traceTimeline';
import { TraceTimelineView } from './traceTimelineView';

export interface TraceHost {
  page(sessionId: string, params: Record<string, unknown>): Promise<TranscriptPage>;
  payload(sessionId: string, params: Record<string, unknown>): Promise<{ text?: string; path?: string }>;
  openBlob(sessionId: string, path: string): Promise<void>;
  copy(text: string): Promise<void>;
  /** Back to the conversation, e.g. to answer a pending approval. */
  showChat(): void;
}

const EARLIER_HEIGHT = 40;
const OVERSCAN_ROWS = 12;
const FOLLOW_PX = 24;
const SEARCH_DELAY_MS = 120;
const LEVELS: Array<[TraceLevel, string, string]> = [
  ['turns', 'Turns', 'the steps inside each turn'],
  ['calls', 'Calls', 'the tool calls under each reply'],
  ['subcalls', 'Subcalls', 'the calls made by subagents'],
];

export class TracePane {
  readonly root = createEl('div', 'trace-pane');
  private readonly list = createEl('div', 'trace-list');
  private readonly sizer = createEl('div', 'trace-sizer');
  private readonly earlier = createEl('button', 'trace-earlier') as HTMLButtonElement;
  private readonly message = createEl('div', 'trace-message');
  private readonly detail = createEl('aside', 'trace-detail');
  private readonly approval = createEl('div', 'trace-approval');
  private readonly stats = createEl('span', 'trace-stats');
  private readonly failures = createEl('button', 'trace-failures') as HTMLButtonElement;
  private readonly search = createEl('input', 'trace-search-input') as HTMLInputElement;
  private readonly searchCount = createEl('span', 'trace-search-count');
  private readonly durationSwitch = createEl('button', 'trace-switch') as HTMLButtonElement;
  private readonly levelSwitches = new Map<TraceLevel, HTMLButtonElement>();
  private readonly timeline: TraceTimelineView;
  private readonly rendered = new Map<string, { node: HTMLElement; signature: string }>();
  private readonly resize: ResizeObserver;

  private sessionId: string | null = null;
  private store: TraceStore | null = null;
  private running = false;
  private visible = false;
  private model: TraceModel = buildTrace([], false);
  private rows: TraceRow[] = [];
  private shown: TraceRow[] = [];
  private byId = new Map<string, TraceRow>();
  private fold: TraceFold = emptyFold();
  private mode: TimelineMode = 'sequence';
  private query = '';
  private selectedId: string | null = null;
  private detailOpen = false;
  private inspector: TraceDetailView | null = null;
  private follow = true;
  /** Scroll offsets are lost while the pane is hidden or detached, so the last one seen is kept here. */
  private scrollTop = 0;
  private laidOut = false;
  private tick: ReturnType<typeof setInterval> | null = null;
  private searchTimer: ReturnType<typeof setTimeout> | null = null;

  constructor(private readonly host: TraceHost) {
    this.timeline = new TraceTimelineView({
      rowOf: (id) => this.byId.get(id),
      onPick: (id) => {
        this.jumpTo(id);
        this.focusList();
      },
    });
    this.root.hidden = true;
    this.root.setAttribute('role', 'tabpanel');
    this.root.setAttribute('aria-label', 'Trajectory');
    this.list.tabIndex = 0;
    this.list.setAttribute('role', 'listbox');
    this.list.setAttribute('aria-label', 'Steps');
    this.detail.hidden = true;
    this.approval.hidden = true;
    this.earlier.type = 'button';
    this.earlier.textContent = 'Load earlier steps';
    this.earlier.onclick = () => void this.loadEarlier();
    this.sizer.append(this.earlier);
    this.list.append(this.sizer, this.message);
    const body = createEl('div', 'trace-body');
    body.append(this.list, this.detail);
    this.root.append(this.buildToolbar(), this.timeline.root, this.approval, body);
    this.list.addEventListener('scroll', () => {
      const { scrollTop, clientHeight } = this.list;
      if (!clientHeight) return;
      // Only moving there counts: a list that shrinks or grows under the reader changes nothing.
      if (this.atEnd()) {
        if (scrollTop > this.scrollTop) this.follow = true;
      } else if (scrollTop < this.scrollTop) this.follow = false;
      this.scrollTop = scrollTop;
      this.paintRows();
    });
    this.list.addEventListener('click', (event) => this.onRowClick(event));
    this.root.addEventListener('keydown', (event) => this.onKey(event));
    this.resize = new ResizeObserver(() => this.onLayout());
    this.resize.observe(this.list);
  }

  /** Opens the tab for a session; reopening the same one keeps its position, folds and selection. */
  show(sessionId: string, running: boolean): void {
    this.visible = true;
    this.root.hidden = false;
    if (this.sessionId !== sessionId) this.reset(sessionId);
    this.running = running;
    this.rebuild();
    // The first layout activates the store; a pane that was already on screen gets no such event.
    if (this.list.clientHeight > 0) this.store?.setActive(true);
  }

  hide(): void {
    this.visible = false;
    this.root.hidden = true;
    this.store?.setActive(false);
    this.syncTick();
  }

  setRunning(sessionId: string | null, running: boolean): void {
    if (this.sessionId !== sessionId || this.running === running) return;
    this.running = running;
    if (this.visible) this.rebuild();
  }

  setApproval(toolName: string | null, others = 0): void {
    this.approval.hidden = toolName === null;
    if (toolName === null) return;
    const review = createEl('button', 'btn small primary', 'Review in Chat') as HTMLButtonElement;
    review.type = 'button';
    review.onclick = () => this.host.showChat();
    this.approval.replaceChildren(createEl('span', undefined, `${toolName} is waiting for your approval${others > 0 ? ` · ${others} more` : ''}`), review);
  }

  onRecord(sessionId: string, seq: number, kind: string): void {
    if (this.sessionId === sessionId) this.store?.announce(seq, kind);
  }

  onEngineReplaced(): void {
    this.store?.invalidate();
  }

  dispose(): void {
    this.hide();
    this.store?.dispose();
    this.store = null;
    this.sessionId = null;
    this.resize.disconnect();
    if (this.searchTimer !== null) clearTimeout(this.searchTimer);
  }

  /** Leaving the chat screen detaches the pane without hiding it; it must not keep polling the engine. */
  private onLayout(): void {
    const laidOut = this.list.clientHeight > 0;
    const returned = laidOut && !this.laidOut;
    this.laidOut = laidOut;
    this.store?.setActive(this.visible && laidOut);
    if (!laidOut || !this.visible) return;
    if (returned) this.list.scrollTop = this.scrollTop;
    this.paint();
  }

  private reset(sessionId: string): void {
    this.store?.dispose();
    this.sessionId = sessionId;
    this.fold = emptyFold();
    this.query = '';
    this.search.value = '';
    this.selectedId = null;
    this.detailOpen = false;
    this.follow = true;
    this.scrollTop = 0;
    this.timeline.reset();
    this.inspector = null;
    this.store = new TraceStore({ page: (params) => this.host.page(sessionId, params) }, () => this.onStoreChange());
  }

  private buildToolbar(): HTMLElement {
    const bar = createEl('div', 'trace-toolbar');
    const switches = createEl('div', 'trace-switches');
    this.durationSwitch.type = 'button';
    this.durationSwitch.append(glyph('<circle cx="12" cy="12" r="8.5"/><polyline points="12 7.5 12 12 15 14"/>'), createEl('span', undefined, 'Duration'));
    this.durationSwitch.title = 'Scale the timeline by time. The engine does not log model calls, so model time is inferred from the gap before each reply.';
    this.durationSwitch.onclick = () => {
      this.mode = this.mode === 'duration' ? 'sequence' : 'duration';
      this.paint();
    };
    switches.append(this.durationSwitch);
    for (const [level, label, what] of LEVELS) {
      const button = createEl('button', 'trace-switch') as HTMLButtonElement;
      button.type = 'button';
      button.append(glyph('<rect x="4" y="4" width="16" height="16" rx="2.5"/><line x1="8.5" y1="12" x2="15.5" y2="12"/><line class="plus" x1="12" y1="8.5" x2="12" y2="15.5"/>'),
        createEl('span', undefined, label));
      button.title = `Show or hide ${what}`;
      button.onclick = () => {
        setLevelFolded(this.fold, level, !this.fold.folded[level]);
        this.relist();
      };
      this.levelSwitches.set(level, button);
      switches.append(button);
    }
    this.failures.type = 'button';
    this.failures.title = 'Go to the next failed step';
    this.failures.onclick = () => this.nextFailure();
    const box = createEl('label', 'trace-search');
    this.search.type = 'search';
    this.search.placeholder = 'Search';
    this.search.spellcheck = false;
    this.search.setAttribute('aria-label', 'Search steps');
    this.search.oninput = () => {
      if (this.searchTimer !== null) clearTimeout(this.searchTimer);
      this.searchTimer = setTimeout(() => {
        this.query = this.search.value;
        this.relist();
      }, SEARCH_DELAY_MS);
    };
    box.append(glyph('<circle cx="11" cy="11" r="6.5"/><line x1="20" y1="20" x2="16" y2="16"/>'), this.search, this.searchCount);
    bar.append(switches, this.stats, this.failures, box);
    return bar;
  }

  private onStoreChange(): void {
    if (this.visible) this.rebuild();
  }

  /** Records or the running state changed: everything downstream is derived again. */
  private rebuild(): void {
    const place = this.follow ? null : this.placeOf(this.rowsInView());
    // A turn whose last records are still on their way has not been cut off, it is about to end.
    this.model = buildTrace(this.store?.records ?? [], this.running || (this.store?.behind ?? false));
    this.rows = buildRows(this.model);
    this.byId = new Map(this.rows.map((row) => [row.id, row]));
    if (this.selectedId !== null && !this.byId.has(this.selectedId)) {
      this.selectedId = null;
      this.detailOpen = false;
    }
    this.shown = visibleRows(this.rows, this.fold, this.query);
    this.paint();
    place?.();
    this.syncTick();
  }

  /** The reader changed what is listed, by folding or searching; the step they were on stays put. */
  private relist(): void {
    const inView = this.rowsInView();
    const selected = inView.filter((row) => row.id === this.selectedId);
    const place = this.follow && !selected.length ? null : this.placeOf([...selected, ...inView]);
    this.shown = visibleRows(this.rows, this.fold, this.query);
    if (place) this.follow = false;
    this.paint();
    if (!place) return;
    place();
    this.follow = this.atEnd();
  }

  private rowsInView(): TraceRow[] {
    const { scrollTop, clientHeight } = this.list;
    const from = Math.max(0, Math.ceil((scrollTop - this.offset) / ROW_HEIGHT));
    return this.shown.slice(from, Math.floor((scrollTop - this.offset + clientHeight) / ROW_HEIGHT));
  }

  /**
   * Remembers where rows are on screen and returns the step that puts the list back: the first of them
   * still listed, or else what now stands for it, returns to the same height.
   */
  private placeOf(rows: TraceRow[]): () => void {
    const position = new Map(this.shown.map((row, index) => [row.id, index]));
    const offsetOf = (id: string): number => this.offset + (position.get(id) ?? 0) * ROW_HEIGHT - this.list.scrollTop;
    // The stand-in head of a turn whose start is not loaded moves away as soon as it is.
    const anchors = rows.filter((row) => row.source.type !== 'note' || row.source.record !== null)
      .map((row) => ({ row, top: offsetOf(row.id) }));
    return () => {
      const now = new Map(this.shown.map((row, index) => [row.id, index]));
      let index = -1;
      const anchor = anchors.find(({ row }) => (index = now.get(row.id) ?? -1) >= 0)
        ?? anchors.find(({ row }) => (index = this.listedAncestor(row, now)) >= 0);
      if (!anchor) return;
      this.list.scrollTop = this.offset + index * ROW_HEIGHT - anchor.top;
      this.paintRows();
    };
  }

  private listedAncestor(row: TraceRow, listed: Map<string, number>): number {
    for (let level = row.ancestors.length - 1; level >= 0; level -= 1) {
      const index = listed.get(row.ancestors[level].id);
      if (index !== undefined) return index;
    }
    return -1;
  }

  private atEnd(): boolean {
    const { scrollHeight, scrollTop, clientHeight } = this.list;
    return scrollHeight - scrollTop - clientHeight < FOLLOW_PX;
  }

  private paint(): void {
    this.paintToolbar();
    this.paintDetail();
    this.paintMessage();
    const { list } = this;
    this.earlier.hidden = this.store?.earlierBefore == null;
    this.earlier.disabled = this.store?.loadingEarlier ?? false;
    this.earlier.textContent = this.store?.loadingEarlier ? 'Loading…' : 'Load earlier steps';
    this.sizer.style.height = `${this.offset + this.shown.length * ROW_HEIGHT}px`;
    // The timeline takes its height from the list, so it has to be there before the list is scrolled.
    this.paintTimeline();
    if (this.follow) list.scrollTop = list.scrollHeight;
    this.paintRows();
  }

  private get offset(): number {
    return this.store?.earlierBefore == null ? 0 : EARLIER_HEIGHT;
  }

  private paintRows(): void {
    const { list, shown, offset } = this;
    const first = Math.max(0, Math.floor((list.scrollTop - offset) / ROW_HEIGHT) - OVERSCAN_ROWS);
    const last = Math.min(shown.length, Math.ceil((list.scrollTop - offset + list.clientHeight) / ROW_HEIGHT) + OVERSCAN_ROWS);
    const inView = shown.slice(first, last);
    const keep = new Set(inView.map((row) => row.id));
    for (const [id, { node }] of this.rendered) {
      if (keep.has(id)) continue;
      node.remove();
      this.rendered.delete(id);
    }
    const now = Date.now();
    // Rows are positioned by offset, but stay in reading order for screen readers and text selection.
    let previous: Element = this.earlier;
    inView.forEach((row, position) => {
      const index = first + position;
      const state: RowState = {
        index, total: shown.length, top: offset + index * ROW_HEIGHT, selected: row.id === this.selectedId, now,
        folded: row.folds !== null && isFolded(this.fold, row.folds, row.id), foldable: !this.searching,
      };
      const signature = rowSignature(row, state);
      const current = this.rendered.get(row.id);
      let node = current?.node;
      if (!node || current?.signature !== signature) {
        node = rowView(row, state);
        current?.node.replaceWith(node);
        this.rendered.set(row.id, { node, signature });
      } else syncRow(node, row, state);
      if (previous.nextElementSibling !== node) previous.after(node);
      previous = node;
    });
    if (this.selectedId !== null && keep.has(this.selectedId)) list.setAttribute('aria-activedescendant', rowDomId(this.selectedId));
    else list.removeAttribute('aria-activedescendant');
  }

  private paintTimeline(): void {
    this.timeline.root.hidden = this.rows.length === 0;
    if (!this.timeline.viewport) return;
    const layout = this.mode === 'duration'
      ? durationLayout(this.model, this.rows, this.timeline.viewport, Date.now())
      : sequenceLayout(this.rows, this.timeline.viewport);
    this.timeline.render(layout, this.selectedId, this.searching ? new Set(this.shown.map((row) => row.id)) : null);
  }

  private paintToolbar(): void {
    const { stats } = this.model;
    this.durationSwitch.setAttribute('aria-pressed', String(this.mode === 'duration'));
    for (const [level, button] of this.levelSwitches) {
      button.setAttribute('aria-pressed', String(!this.fold.folded[level]));
      button.disabled = this.searching;
    }
    const parts = [plural(stats.turns, 'turn'), `≈ ${plural(stats.replies, 'model call')}`, plural(stats.calls, 'tool call')];
    if (stats.usage.input > 0) {
      parts.push(`${compactCount(stats.usage.input + stats.usage.output)} tokens`);
      parts.push(`${Math.round((stats.usage.cached / stats.usage.input) * 100)}% cached`);
    }
    this.stats.textContent = this.rows.length ? parts.join(' · ') : '';
    this.stats.title = `${this.offset ? 'Loaded steps only. ' : ''}Model calls are inferred from the replies and pauses in the log. Tokens exclude subagents.`;
    this.failures.hidden = stats.failed === 0;
    this.failures.textContent = `${stats.failed} failed`;
    this.searchCount.textContent = this.searching ? String(this.shown.length) : '';
    this.searchCount.title = this.offset ? 'Matches in the loaded steps' : 'Matches';
  }

  private paintDetail(): void {
    const row = this.detailOpen && this.selectedId !== null ? this.byId.get(this.selectedId) : undefined;
    this.detail.hidden = !row;
    if (!row || this.sessionId === null) return;
    if (!this.inspector) {
      const sessionId = this.sessionId;
      this.inspector = new TraceDetailView({
        payload: (seq, field, index) => this.host.payload(sessionId, index === undefined ? { seq, field } : { seq, field, index }),
        openFile: (path) => this.host.openBlob(sessionId, path),
        copy: (text) => this.host.copy(text),
        close: () => this.closeDetail(),
      });
      this.detail.replaceChildren(this.inspector.root);
    }
    this.inspector.update(row);
  }

  private paintMessage(): void {
    const { message, store } = this;
    message.hidden = this.shown.length > 0;
    if (message.hidden) return;
    if (this.rows.length) {
      message.replaceChildren(createEl('p', undefined, `No loaded step matches “${this.query.trim()}”.`));
      if (this.store?.records.some((record) => Object.keys(record).some((key) => key.endsWith('_ref')))) {
        message.append(createEl('p', undefined, 'Results longer than 32 KB are only searched by their opening part.'));
      }
    } else if (store?.phase === 'failed') {
      const retry = createEl('button', 'btn small', 'Try again') as HTMLButtonElement;
      retry.type = 'button';
      retry.onclick = () => store.retry();
      message.replaceChildren(createEl('p', undefined, `The steps could not be loaded: ${store.error ?? 'unknown error'}`), retry);
    } else if (store?.phase === 'ready') {
      message.replaceChildren(createEl('p', undefined, 'No steps yet. Send a message to see each reply and tool call here.'));
    } else {
      message.replaceChildren(createEl('p', undefined, 'Loading steps…'));
    }
  }

  private get searching(): boolean {
    return searchPattern(this.query) !== null;
  }

  private onRowClick(event: MouseEvent): void {
    const target = event.target as HTMLElement;
    const row = this.byId.get(target.closest<HTMLElement>('.trace-row')?.dataset.rowId ?? '');
    if (!row) return;
    if (row.folds && target.closest('.trace-chevron')) {
      this.toggleRow(row);
      this.focusList();
      return;
    }
    // Dragging over a row to copy from it is not a request to open it.
    if (!(window.getSelection()?.isCollapsed ?? true)) return;
    if (this.selectedId === row.id && this.detailOpen) this.closeDetail();
    else this.select(row.id, true);
  }

  private toggleRow(row: TraceRow): void {
    if (!row.folds || this.searching) return;
    toggleFold(this.fold, row.folds, row.id);
    this.relist();
  }

  private select(id: string, open: boolean): void {
    this.selectedId = id;
    if (open) this.detailOpen = true;
    // Opening the inspector can shrink the list, which must not pull a selected row out of view.
    this.follow = false;
    this.paint();
    this.scrollToRow(id);
    this.follow = this.atEnd();
    this.timeline.reveal(id);
  }

  private closeDetail(): void {
    this.detailOpen = false;
    this.paint();
    this.focusList();
  }

  private focusList(): void {
    this.list.focus({ preventScroll: true });
  }

  /** From the timeline or the failure counter: open whatever hides the step, then bring it into view. */
  private jumpTo(id: string): void {
    const row = this.byId.get(id);
    if (!row) return;
    if (this.searching && !this.shown.includes(row)) {
      this.search.value = '';
      this.query = '';
    }
    revealRow(this.fold, row);
    this.shown = visibleRows(this.rows, this.fold, this.query);
    this.select(id, true);
  }

  private nextFailure(): void {
    const failed = this.rows.filter((row) => row.status === 'failed');
    if (!failed.length) return;
    const current = this.rows.findIndex((row) => row.id === this.selectedId);
    this.jumpTo((failed.find((row) => this.rows.indexOf(row) > current) ?? failed[0]).id);
  }

  private scrollToRow(id: string): void {
    const index = this.shown.findIndex((row) => row.id === id);
    if (index < 0) return;
    const { list } = this;
    const top = this.offset + index * ROW_HEIGHT;
    if (top < list.scrollTop) list.scrollTop = top - ROW_HEIGHT;
    else if (top + ROW_HEIGHT > list.scrollTop + list.clientHeight) list.scrollTop = top + ROW_HEIGHT * 2 - list.clientHeight;
  }

  private onKey(event: KeyboardEvent): void {
    if (event.metaKey || event.ctrlKey || event.altKey) return;
    if (event.key === 'Escape') {
      if (event.target === this.search && this.search.value) {
        this.search.value = '';
        this.query = '';
        this.relist();
      } else if (this.detailOpen) this.closeDetail();
      else return;
      event.preventDefault();
      return;
    }
    if (event.target !== this.list || !this.shown.length) return;
    const index = this.shown.findIndex((row) => row.id === this.selectedId);
    const row = this.shown[index] as TraceRow | undefined;
    const from = index >= 0 ? index : this.nearestIndex();
    const move = (next: number): void => this.select(this.shown[Math.max(0, Math.min(this.shown.length - 1, next))].id, false);
    if (event.key === 'ArrowDown') move(from + 1);
    else if (event.key === 'ArrowUp') move(index >= 0 ? index - 1 : from);
    else if (event.key === 'Home') move(0);
    else if (event.key === 'End') move(this.shown.length - 1);
    else if (event.key === 'Enter' && row) this.select(row.id, true);
    else if (event.key === 'ArrowLeft' && row?.folds && !isFolded(this.fold, row.folds, row.id)) this.toggleRow(row);
    else if (event.key === 'ArrowRight' && row?.folds && isFolded(this.fold, row.folds, row.id)) this.toggleRow(row);
    else return;
    event.preventDefault();
  }

  /** Where the arrow keys start when the selected step is not listed: what it was folded into, or the view. */
  private nearestIndex(): number {
    const selected = this.selectedId === null ? undefined : this.byId.get(this.selectedId);
    const folded = selected ? this.listedAncestor(selected, new Map(this.shown.map((row, index) => [row.id, index]))) : -1;
    if (folded >= 0) return folded;
    const [first] = this.rowsInView();
    return first ? this.shown.indexOf(first) - 1 : -1;
  }

  /** Older turns are added above the step the reader is on, so the list must not be pinned to its end. */
  private async loadEarlier(): Promise<void> {
    this.follow = false;
    await this.store?.loadEarlier();
  }

  /** Elapsed times of whatever is still running. */
  private syncTick(): void {
    const needed = this.visible && this.model.turns.some((turn) => turn.status === 'running');
    if (needed && this.tick === null) {
      this.tick = setInterval(() => {
        this.paintRows();
        if (this.mode === 'duration') this.paintTimeline();
      }, 1000);
    } else if (!needed && this.tick !== null) {
      clearInterval(this.tick);
      this.tick = null;
    }
  }
}

function glyph(paths: string): SVGElement {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '2');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');
  svg.setAttribute('aria-hidden', 'true');
  svg.classList.add('ic');
  svg.innerHTML = paths;
  return svg;
}

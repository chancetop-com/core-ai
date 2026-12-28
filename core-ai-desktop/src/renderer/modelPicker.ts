// The control below the message box that says which model answers and how much it thinks, and the menu it opens.
// The first page stays short however many models are connected: a few models, the connections, the thinking level.
// Everything else is one step away, in a second pane or through the search.
import { createEl } from './chat/transcriptView';
import { choiceKey, findEntry, quickModels, rememberPick, searchModels, type ModelChoice, type ModelEntry, type ModelSource } from './modelMenu';
import { thinkingLabel } from './thinkingMenu';

export interface PickerView {
  sources: ModelSource[];
  connectionId: string | null;
  model: string | null;
  /** Shown while no model is known. */
  placeholder: string;
  /** What new chats start with. */
  startKey: string | null;
  /** Why the model cannot change right now. */
  locked: string | null;
  /** The levels the model takes, or null when it leaves no choice. */
  levels: string[] | null;
  level: string;
  /** The level another model would run with, if one was picked for it. */
  levelOf(choice: ModelChoice): string | null;
  pickModel(choice: ModelChoice): void;
  pickLevel(level: string): void;
}

interface Row {
  id: string;
  label: string;
  title?: string;
  /** Beside the label, quieter. */
  note?: string | null;
  badge?: string;
  /** At the end of the line. */
  detail?: string;
  current?: boolean;
  disabled?: boolean;
  /** Opens the second pane. */
  pane?: () => Pane;
  run?: () => void;
}
type Block = Row[] | { heading: string } | { hint: string } | 'line';
interface Pane { id: string; label: string; blocks: Block[] }

const RECENT_KEY = 'coreai.recentModels';
const SHORT_LIST = 9;
const HOVER_MS = 110;
const EDGE = 8;
const GAP = 6;
const ICONS = {
  search: '<circle cx="11" cy="11" r="7"/><line x1="20" y1="20" x2="16.5" y2="16.5"/>',
  check: '<polyline points="20 6 9 17 4 12"/>',
  more: '<polyline points="9 18 15 12 9 6"/>',
  open: '<polyline points="6 9 12 15 18 9"/>',
};

export function recentModels(): string[] {
  try {
    const saved: unknown = JSON.parse(localStorage.getItem(RECENT_KEY) ?? '[]');
    return Array.isArray(saved) ? saved.filter((key): key is string => typeof key === 'string') : [];
  } catch {
    return [];
  }
}

function icon(name: keyof typeof ICONS): SVGElement {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  for (const [key, value] of Object.entries({ viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', 'stroke-width': '2', 'stroke-linecap': 'round', 'stroke-linejoin': 'round', 'aria-hidden': 'true', class: `ic ${name}` })) svg.setAttribute(key, value);
  svg.innerHTML = ICONS[name];
  return svg;
}

/** Works the same for a level that is a setting and for one that is a model of its own. */
export function currentLevels(view: PickerView): { levels: string[]; level: string; pick: (level: string) => void; locked: string | null } | null {
  const entry = findEntry(view.sources, activeKey(view));
  if (entry?.variants.length) {
    return {
      levels: entry.variants.map((variant) => variant.level),
      level: entry.variants.find((variant) => variant.choice.key === activeKey(view))?.level ?? '',
      pick: (level) => {
        const variant = entry.variants.find((item) => item.level === level);
        if (variant) view.pickModel(variant.choice);
      },
      locked: view.locked,
    };
  }
  return view.levels ? { levels: view.levels, level: view.level, pick: view.pickLevel, locked: null } : null;
}

function activeKey(view: PickerView): string | null {
  return view.connectionId && view.model ? choiceKey(view.connectionId, view.model) : null;
}

export class ModelPicker {
  private view: PickerView | null = null;
  private anchor: HTMLButtonElement | null = null;
  private root: HTMLElement | null = null;
  private body: HTMLElement | null = null;
  /** Below the list, so that it stays in sight however long that is. */
  private foot: HTMLElement | null = null;
  private search: HTMLInputElement | null = null;
  private flyout: { pane: Pane; from: string; node: HTMLElement } | null = null;
  private rows: Row[] = [];
  private flyoutRows: Row[] = [];
  /** The line the keyboard is on, and whether that is in the second pane. */
  private cursor: { id: string | null; inFlyout: boolean } = { id: null, inFlyout: false };
  private hover: ReturnType<typeof setTimeout> | null = null;
  private dispose: (() => void) | null = null;

  /** The control for the composer, which is drawn anew whenever something changes; an open menu stays and follows. */
  button(view: PickerView): HTMLButtonElement {
    this.view = view;
    const button = createEl('button', 'model-pill');
    button.type = 'button';
    const entry = findEntry(view.sources, activeKey(view));
    const thinking = currentLevels(view);
    button.append(createEl('span', 'model-pill-name', entry?.label ?? view.model ?? view.placeholder));
    if (thinking && thinking.level && thinking.level !== 'off') button.append(createEl('span', 'model-pill-level', thinkingLabel(thinking.level)));
    button.append(icon('open'));
    button.dataset.model = view.model ?? '';
    button.dataset.level = thinking?.level ?? '';
    button.disabled = view.sources.length === 0 && !thinking;
    button.title = [entry ? `${entry.choice.model} · ${entry.source}` : view.placeholder, thinking ? `Thinking: ${thinkingLabel(thinking.level)}` : null].filter(Boolean).join('\n');
    button.setAttribute('aria-haspopup', 'dialog');
    button.setAttribute('aria-expanded', String(this.root !== null));
    button.setAttribute('aria-label', `Model: ${button.title.replace('\n', ', ')}`);
    button.onclick = () => (this.root ? this.close(true) : this.open());
    this.anchor = button;
    if (this.root) {
      if (button.disabled) this.close();
      // The composer puts the button in place after this returns.
      else queueMicrotask(() => this.draw());
    }
    return button;
  }

  close(focusAnchor = false): void {
    if (!this.root) return;
    this.dispose?.();
    this.dispose = null;
    this.stopHover();
    const { root, anchor } = this;
    this.root = this.body = this.foot = this.search = null;
    this.closeFlyout();
    root.remove();
    anchor?.setAttribute('aria-expanded', 'false');
    if (focusAnchor && anchor?.isConnected) anchor.focus();
  }

  private open(): void {
    const { view } = this;
    if (!view) return;
    const root = createEl('div', 'model-menu');
    root.setAttribute('role', 'dialog');
    root.setAttribute('aria-label', 'Model and thinking');
    root.tabIndex = -1;
    const field = createEl('label', 'model-search');
    const search = createEl('input');
    search.type = 'text';
    search.placeholder = 'Search models';
    search.spellcheck = false;
    search.setAttribute('role', 'combobox');
    search.setAttribute('aria-label', 'Search models');
    search.setAttribute('aria-controls', 'model-menu-list');
    search.setAttribute('aria-expanded', 'true');
    search.oninput = () => {
      this.closeFlyout();
      this.cursor = { id: null, inFlyout: false };
      this.draw();
      if (search.value.trim()) this.move(1);
    };
    field.append(icon('search'), search);
    field.hidden = view.sources.flatMap((source) => source.entries).length < SHORT_LIST;
    const body = createEl('div', 'model-menu-body');
    body.id = 'model-menu-list';
    body.setAttribute('role', 'listbox');
    const foot = createEl('div', 'model-menu-foot');
    foot.setAttribute('role', 'listbox');
    foot.setAttribute('aria-label', 'Thinking');
    root.append(field, body, foot);
    Object.assign(this, { root, body, foot, search, cursor: { id: null, inFlyout: false } });
    document.body.append(root);
    this.anchor?.setAttribute('aria-expanded', 'true');
    this.draw();

    const inside = (node: EventTarget | null): boolean => node instanceof Node && [root, this.flyout?.node, this.anchor].some((part) => part?.contains(node));
    const onDown = (event: MouseEvent): void => { if (!inside(event.target)) this.close(); };
    const onFocus = (event: FocusEvent): void => { if (!inside(event.target)) this.close(); };
    const onKey = (event: KeyboardEvent): void => this.key(event);
    const onResize = (): void => this.close();
    document.addEventListener('mousedown', onDown, true);
    document.addEventListener('focusin', onFocus);
    // Before the app's own shortcuts: Escape closes this menu and nothing behind it.
    document.addEventListener('keydown', onKey, true);
    window.addEventListener('resize', onResize);
    this.dispose = () => {
      document.removeEventListener('mousedown', onDown, true);
      document.removeEventListener('focusin', onFocus);
      document.removeEventListener('keydown', onKey, true);
      window.removeEventListener('resize', onResize);
    };
    (field.hidden ? root : search).focus();
  }

  // --- what is listed

  private firstPage(view: PickerView): Block[] {
    const query = this.search?.value.trim() ?? '';
    const note: Block[] = view.locked ? [{ hint: view.locked }] : [];
    if (query) {
      const found = searchModels(view.sources, query);
      return [...note, found.length ? found.map((entry) => this.modelRow(view, entry, 'found', true)) : { hint: `No model matches “${query}”` }];
    }
    const total = view.sources.flatMap((source) => source.entries).length;
    const blocks: Block[] = [...note];
    if (total < SHORT_LIST) {
      for (const source of view.sources) {
        if (view.sources.length > 1) blocks.push({ heading: source.label });
        blocks.push(source.entries.length ? source.entries.map((entry) => this.modelRow(view, entry, 'all', false)) : { hint: source.problem ?? '' });
      }
    } else {
      const quick = this.quick(view);
      blocks.push(quick.map((entry) => this.modelRow(view, entry, 'quick', view.sources.length > 1)), 'line');
      blocks.push(view.sources.map((source) => ({
        id: `source ${source.connectionId}`, label: source.label, detail: source.problem ? 'Unavailable' : String(source.entries.length),
        title: source.problem ?? undefined, pane: () => this.sourcePane(view, source),
      })));
    }
    return blocks;
  }

  private thinkingRow(view: PickerView): Block[] {
    const thinking = currentLevels(view);
    if (!thinking || this.search?.value.trim()) return [];
    return ['line', [{ id: 'thinking', label: 'Thinking', detail: thinkingLabel(thinking.level), pane: () => this.thinkingPane(view) }]];
  }

  private sourcePane(view: PickerView, source: ModelSource): Pane {
    const vendors = new Map<string, ModelEntry[]>();
    for (const entry of source.entries) vendors.set(entry.vendor ?? 'Other', [...(vendors.get(entry.vendor ?? 'Other') ?? []), entry]);
    const blocks: Block[] = source.problem ? [{ hint: source.problem }] : [];
    for (const [vendor, entries] of vendors) {
      if (vendors.size > 1) blocks.push({ heading: vendor });
      blocks.push(entries.map((entry) => this.modelRow(view, entry, 'source', false)));
    }
    return { id: `source ${source.connectionId}`, label: source.label, blocks };
  }

  private thinkingPane(view: PickerView): Pane {
    const thinking = currentLevels(view);
    const row = (level: string): Row => ({
      id: `level ${level}`, label: thinkingLabel(level), note: level === 'off' ? 'Up to the model' : null, current: level === thinking?.level,
      disabled: Boolean(thinking?.locked), title: thinking?.locked ?? undefined, run: () => thinking?.pick(level),
    });
    const levels = thinking?.levels ?? [];
    const fixed = levels.filter((level) => level !== 'off');
    const blocks: Block[] = [{ hint: 'Higher levels take longer and use more tokens.' }, fixed.map(row)];
    if (levels.includes('off')) blocks.push('line', [row('off')]);
    return { id: 'thinking', label: 'Thinking', blocks };
  }

  private quick(view: PickerView): ModelEntry[] {
    return quickModels(view.sources, activeKey(view), view.startKey, recentModels());
  }

  private modelRow(view: PickerView, entry: ModelEntry, place: string, withSource: boolean): Row {
    const isCurrent = (choice: ModelChoice): boolean => choice.key === activeKey(view);
    const current = isCurrent(entry.choice);
    const level = entry.variants.find((variant) => variant.choice.key === entry.choice.key)?.level ?? (current ? view.levels && view.level : view.levelOf(entry.choice));
    return {
      id: `${place} ${entry.key}`, label: entry.label, title: view.locked && !current ? view.locked : `${entry.choice.title} · ${entry.source}`,
      note: level && level !== 'off' ? thinkingLabel(level) : null,
      badge: view.startKey !== null && (entry.choice.key === view.startKey || entry.variants.some((variant) => variant.choice.key === view.startKey)) ? 'Default' : undefined,
      detail: withSource ? entry.source : undefined, current, disabled: Boolean(view.locked) && !current,
      run: () => {
        if (current) return;
        try {
          localStorage.setItem(RECENT_KEY, JSON.stringify(rememberPick(this.quick(view), view.sources, entry.choice.key)));
        } catch {
          // Only the order of the first page depends on it.
        }
        view.pickModel(entry.choice);
      },
    };
  }

  // --- drawing

  private draw(): void {
    const { root, body, foot, view, anchor } = this;
    if (!root || !body || !foot || !view) return;
    if (!anchor?.isConnected) {
      this.close();
      return;
    }
    const scrolled = body.scrollTop;
    this.rows = [...this.fill(body, this.firstPage(view), false), ...this.fill(foot, this.thinkingRow(view), false)];
    body.scrollTop = scrolled;
    const place = anchor.getBoundingClientRect();
    root.style.maxHeight = `${Math.max(180, place.top - GAP - EDGE)}px`;
    root.style.left = `${Math.max(EDGE, Math.min(place.right - root.offsetWidth, window.innerWidth - root.offsetWidth - EDGE))}px`;
    root.style.bottom = `${window.innerHeight - place.top + GAP}px`;
    const { flyout } = this;
    if (flyout) {
      const row = this.rows.find((item) => item.id === flyout.from);
      if (row?.pane) this.openFlyout(row);
      else this.closeFlyout();
    }
    this.mark();
  }

  private fill(parent: HTMLElement, blocks: Block[], inFlyout: boolean): Row[] {
    parent.replaceChildren();
    const rows: Row[] = [];
    for (const block of blocks) {
      if (block === 'line') parent.append(createEl('div', 'model-menu-line'));
      else if ('heading' in block) parent.append(createEl('div', 'model-menu-heading', block.heading));
      else if ('hint' in block) parent.append(createEl('div', 'model-menu-hint', block.hint));
      else {
        for (const row of block) {
          rows.push(row);
          parent.append(this.rowNode(row, inFlyout));
        }
      }
    }
    return rows;
  }

  private rowNode(row: Row, inFlyout: boolean): HTMLElement {
    const node = createEl('div', 'model-row');
    node.id = `model-row-${encodeURIComponent(row.id)}`;
    node.dataset.row = row.id;
    node.setAttribute('role', 'option');
    node.setAttribute('aria-selected', String(row.current === true));
    if (row.disabled) node.setAttribute('aria-disabled', 'true');
    if (row.pane) node.setAttribute('aria-haspopup', 'listbox');
    if (row.title) node.title = row.title;
    node.append(createEl('span', 'model-row-label', row.label));
    if (row.note) node.append(createEl('span', 'model-row-note', row.note));
    if (row.badge) node.append(createEl('span', 'model-row-badge', row.badge));
    node.append(createEl('span', 'model-row-detail', row.detail ?? ''));
    const end = createEl('span', 'model-row-end');
    if (row.pane) end.append(icon('more'));
    else if (row.current) end.append(icon('check'));
    node.append(end);
    // Keeps the focus in the search field.
    node.onmousedown = (event) => event.preventDefault();
    node.onclick = () => this.activate(row, false);
    node.onmousemove = () => {
      if (this.cursor.id === row.id) return;
      this.cursor = { id: row.id, inFlyout };
      this.mark();
      if (inFlyout) this.stopHover();
      else this.hoverSoon(row);
    };
    return node;
  }

  /** The pointer crosses other lines on its way to the second pane, so that one waits a moment before it changes. */
  private hoverSoon(row: Row): void {
    this.stopHover();
    if (this.flyout?.from === row.id) return;
    this.hover = setTimeout(() => (row.pane ? this.openFlyout(row) : this.closeFlyout()), HOVER_MS);
  }

  private stopHover(): void {
    if (this.hover) clearTimeout(this.hover);
    this.hover = null;
  }

  private openFlyout(row: Row): void {
    const { root } = this;
    if (!row.pane || !root) return;
    this.stopHover();
    const pane = row.pane();
    let node = this.flyout?.node;
    const scrolled = this.flyout?.from === row.id ? node?.scrollTop ?? 0 : 0;
    if (!node) {
      node = createEl('div', 'model-menu model-flyout');
      node.setAttribute('role', 'listbox');
      node.onmouseenter = () => this.stopHover();
      document.body.append(node);
    }
    node.dataset.pane = pane.id;
    node.setAttribute('aria-label', pane.label);
    this.flyout = { pane, from: row.id, node };
    this.flyoutRows = this.fill(node, pane.blocks, true);
    const menu = root.getBoundingClientRect();
    const line = [...root.querySelectorAll<HTMLElement>('.model-row')].find((node) => node.dataset.row === row.id)?.getBoundingClientRect() ?? menu;
    const [width, height] = [node.offsetWidth, node.offsetHeight];
    // Beside the menu where there is room, and over it where there is none.
    const right = menu.right + 4 + width <= window.innerWidth - EDGE;
    const left = menu.left - 4 - width >= EDGE;
    node.style.left = `${right ? menu.right + 4 : left ? menu.left - 4 - width : menu.left}px`;
    node.style.top = `${Math.max(EDGE, Math.min(line.top - 6, menu.bottom - height))}px`;
    if (scrolled) node.scrollTop = scrolled;
    else node.querySelector('[aria-selected="true"]')?.scrollIntoView({ block: 'nearest' });
    this.mark();
  }

  private closeFlyout(): void {
    this.stopHover();
    this.flyout?.node.remove();
    this.flyout = null;
    this.flyoutRows = [];
    if (this.cursor.inFlyout) this.cursor = { id: null, inFlyout: false };
    this.mark();
  }

  private mark(): void {
    for (const pane of [this.root, this.flyout?.node]) {
      for (const node of pane?.querySelectorAll<HTMLElement>('.model-row') ?? []) {
        node.classList.toggle('active', node.dataset.row === this.cursor.id);
        node.classList.toggle('open', pane === this.root && node.dataset.row === this.flyout?.from);
      }
    }
    if (this.cursor.id) this.search?.setAttribute('aria-activedescendant', `model-row-${encodeURIComponent(this.cursor.id)}`);
    else this.search?.removeAttribute('aria-activedescendant');
  }

  // --- choosing

  private activate(row: Row, byKeyboard: boolean): void {
    if (row.disabled) return;
    if (row.pane) {
      this.openFlyout(row);
      if (byKeyboard) this.enterFlyout();
      return;
    }
    this.close(true);
    row.run?.();
  }

  private enterFlyout(): void {
    const start = this.flyoutRows.find((row) => row.current) ?? this.flyoutRows[0];
    if (!start) return;
    this.cursor = { id: start.id, inFlyout: true };
    this.mark();
  }

  private move(step: 1 | -1): void {
    const rows = this.cursor.inFlyout ? this.flyoutRows : this.rows;
    if (!rows.length) return;
    const at = rows.findIndex((row) => row.id === this.cursor.id);
    const next = at < 0 ? (step > 0 ? 0 : rows.length - 1) : (at + step + rows.length) % rows.length;
    if (!this.cursor.inFlyout) this.closeFlyout();
    this.cursor = { id: rows[next].id, inFlyout: this.cursor.inFlyout };
    this.mark();
    document.getElementById(`model-row-${encodeURIComponent(rows[next].id)}`)?.scrollIntoView({ block: 'nearest' });
  }

  private key(event: KeyboardEvent): void {
    // An input method is still composing the word.
    if (event.isComposing) return;
    const row = (this.cursor.inFlyout ? this.flyoutRows : this.rows).find((item) => item.id === this.cursor.id);
    const typing = Boolean(this.search?.value);
    if (event.key === 'ArrowDown') this.move(1);
    else if (event.key === 'ArrowUp') this.move(-1);
    else if (event.key === 'Enter') {
      if (!row) return;
      this.activate(row, true);
    } else if (event.key === 'ArrowRight' && !this.cursor.inFlyout && row?.pane && !typing) this.activate(row, true);
    else if ((event.key === 'ArrowLeft' || event.key === 'Escape') && this.cursor.inFlyout) {
      const from = this.flyout?.from ?? null;
      this.closeFlyout();
      this.cursor = { id: from, inFlyout: false };
      this.mark();
    } else if (event.key === 'Escape') this.close(true);
    else if (event.key === 'Tab') this.close(true);
    else return;
    event.preventDefault();
    event.stopPropagation();
  }
}

// The Changes panel: what differs from the last commit, or which files this chat edited.
import type { GitChangedFile, GitChanges, GitFileStatus } from '../../shared/gitChanges';
import { createEl } from '../chat/transcriptView';
import { TraceStore } from '../trace/traceStore';
import { parseEngineDiff, parseUnifiedDiff } from './diffModel';
import { diffView } from './diffView';
import { coalesced, iconButton, messageView, type PanelContext, type PanelHost, type PanelMessage } from './panelHost';
import { collectSessionEdits, type SessionEdit, type SessionEdits, type SessionFile } from './sessionEdits';

type Scope = 'worktree' | 'session';

/** What a card needs to know about a file, whichever of the two lists it comes from. */
interface ChangeRow {
  key: string;
  path: string;
  oldPath: string | null;
  mark: string;
  markTitle: string;
  tone: 'add' | 'del' | 'mod';
  additions: number | null;
  deletions: number | null;
  openable: boolean;
  /** `signature` changes exactly when the content has to be drawn again. */
  load(): Promise<{ signature: string; draw(): HTMLElement[] }>;
}

interface Card {
  row: ChangeRow;
  root: HTMLElement;
  header: HTMLElement;
  body: HTMLElement;
  open: boolean;
  signature: string | null;
  /** Counts the loads of this card, so a slow one cannot overwrite a later one. */
  loads: number;
}

const MARKS: Record<GitFileStatus, [string, string, ChangeRow['tone']]> = {
  modified: ['M', 'Modified', 'mod'],
  added: ['A', 'Added', 'add'],
  untracked: ['A', 'New, not added to git yet', 'add'],
  deleted: ['D', 'Deleted', 'del'],
  renamed: ['R', 'Renamed', 'mod'],
  conflicted: ['!', 'Has merge conflicts', 'del'],
};
const EVENT_DELAY_MS = 500;
/** A short list opens by itself; a long one is an overview first. */
const OPEN_FILES = 5;
const OPEN_LINES = 300;

export class ChangesPane {
  readonly root = createEl('div', 'dock-panel changes-pane');
  private readonly scopes = createEl('div', 'artifact-scope');
  private readonly summary = createEl('div', 'panel-summary');
  private readonly list = createEl('div', 'panel-scroll');
  private readonly cards = new Map<string, Card>();
  private readonly payloads = new Map<number, string>();
  private readonly names = new Map<number, string[]>();
  private readonly reload = coalesced(() => this.load());

  private context: PanelContext = { workspace: null, sessionId: null, restricted: false };
  private visible = false;
  private chosen: Scope | null = null;
  private git: GitChanges | null = null;
  private store: TraceStore | null = null;
  private timer: ReturnType<typeof setTimeout> | null = null;

  constructor(private readonly host: PanelHost) {
    this.root.hidden = true;
    const bar = createEl('div', 'panel-bar');
    bar.append(this.scopes, this.summary, iconButton(host, 'refresh', 'Refresh', () => void this.reload()));
    this.root.append(bar, this.list);
  }

  show(context: PanelContext): void {
    const moved = context.workspace !== this.context.workspace;
    const switched = moved || context.sessionId !== this.context.sessionId;
    const entered = !this.visible;
    this.visible = true;
    this.root.hidden = false;
    const unlocked = this.context.restricted !== context.restricted;
    this.context = context;
    if (moved) {
      this.chosen = null;
      this.git = null;
    }
    if (switched) this.openSession();
    this.store?.setActive(true);
    if (switched || entered || unlocked) {
      this.render();
      void this.reload();
    }
  }

  hide(): void {
    this.visible = false;
    this.root.hidden = true;
    this.store?.setActive(false);
  }

  /** Something may have changed files: a tool finished, a turn ended, or the user came back to the app. */
  invalidate(): void {
    if (!this.visible || this.timer !== null) return;
    this.timer = setTimeout(() => {
      this.timer = null;
      if (this.visible) void this.reload();
    }, EVENT_DELAY_MS);
  }

  onRecord(sessionId: string | null, seq: number, kind: string): void {
    if (sessionId !== null && sessionId === this.context.sessionId) this.store?.announce(seq, kind);
    if (kind === 'tool_result' || kind === 'turn_complete') this.invalidate();
  }

  onEngineReplaced(): void {
    this.store?.invalidate();
  }

  private openSession(): void {
    this.store?.dispose();
    this.payloads.clear();
    this.names.clear();
    const { sessionId } = this.context;
    this.store = sessionId === null ? null : new TraceStore({ page: (params) => this.host.records(sessionId, params) }, () => this.render());
  }

  private get scope(): Scope {
    if (this.chosen) return this.chosen;
    return this.git?.available === false && this.git.reason === 'not-a-repository' ? 'session' : 'worktree';
  }

  private async load(): Promise<void> {
    const { workspace } = this.context;
    if (!workspace) return;
    let git: GitChanges;
    try {
      git = await this.host.bridge.gitChanges(workspace);
    } catch (error) {
      git = { available: false, reason: 'failed', detail: error instanceof Error ? error.message : String(error) };
    }
    if (workspace !== this.context.workspace) return;
    this.git = git;
    this.render();
    if (this.scope === 'worktree') await Promise.all([...this.cards.values()].filter((card) => card.open).map((card) => this.fill(card)));
  }

  private render(): void {
    if (!this.visible) return;
    const { scope } = this;
    this.renderScopes(scope);
    const edits = scope === 'session' ? this.sessionEdits() : null;
    const rows = edits ? edits.files.map((file) => this.sessionRow(file)) : this.git?.available ? this.git.files.map((file) => this.gitRow(file)) : [];
    this.renderSummary(scope, rows);
    const message = rows.length ? null : scope === 'session' ? this.sessionMessage() : this.gitMessage();
    const nodes: HTMLElement[] = message ? [messageView(message)] : this.syncCards(rows);
    if (!rows.length) this.cards.clear();
    if (edits && rows.length) nodes.push(createEl('div', 'panel-note', 'Only edits made with the file tools are listed. Files changed by shell commands show up in the working tree.'));
    if (edits && this.store?.earlierBefore !== null && this.store?.phase === 'ready') nodes.push(this.earlierButton());
    if (scope === 'worktree' && this.git?.available && this.git.truncated) nodes.push(createEl('div', 'panel-note', `Showing the first ${this.git.files.length} changed files.`));
    // Cards that stay in place keep their scroll position and any selected text.
    for (const [index, node] of nodes.entries()) if (this.list.children[index] !== node) this.list.insertBefore(node, this.list.children[index] ?? null);
    while (this.list.children.length > nodes.length) this.list.lastElementChild?.remove();
  }

  private renderScopes(active: Scope): void {
    // Drawn again only when it changes: a refresh between press and release would swallow the click.
    if (this.scopes.dataset.active === active) return;
    this.scopes.dataset.active = active;
    const options: Array<[Scope, string, string]> = [
      ['worktree', 'Uncommitted', 'Everything that differs from the last commit'],
      ['session', 'This chat', 'Files this chat edited, committed or not'],
    ];
    this.scopes.replaceChildren(...options.map(([scope, label, title]) => {
      const button = createEl('button', `artifact-scope-btn${scope === active ? ' active' : ''}`, label) as HTMLButtonElement;
      button.type = 'button';
      button.title = title;
      button.setAttribute('aria-pressed', String(scope === active));
      button.onclick = () => {
        if (scope === this.scope) return;
        this.chosen = scope;
        this.cards.clear();
        this.list.scrollTop = 0;
        this.render();
      };
      return button;
    }));
  }

  private renderSummary(scope: Scope, rows: ChangeRow[]): void {
    this.summary.replaceChildren();
    if (scope === 'worktree' && this.git?.available && this.git.branch) this.summary.append(createEl('span', 'panel-branch', this.git.branch));
    if (!rows.length) return;
    this.summary.append(createEl('span', undefined, rows.length === 1 ? '1 file' : `${rows.length} files`));
    this.summary.append(...counts(sum(rows, 'additions'), sum(rows, 'deletions')));
  }

  private gitMessage(): PanelMessage {
    if (!this.context.workspace) return { title: 'No folder is open' };
    if (!this.git) return { title: 'Reading changes…' };
    if (this.git.available) return { title: 'No uncommitted changes', detail: 'Everything in this folder matches the last commit.' };
    switch (this.git.reason) {
      case 'not-a-repository':
        return {
          title: 'This folder is not a git repository',
          detail: 'Files the agent edited are listed under This chat.',
          action: { label: 'Show this chat', run: () => { this.chosen = 'session'; this.render(); } },
        };
      case 'git-missing':
        return { title: 'git was not found', detail: 'Install git to see uncommitted changes. Files the agent edited are listed under This chat.' };
      case 'restricted':
        return {
          title: 'This workspace is restricted',
          detail: 'A repository can name programs for git to run, so its changes are shown only after you trust the workspace.',
          action: { label: 'Trust this workspace…', run: () => this.host.trustWorkspace() },
        };
      default:
        return { title: 'Could not read the changes', detail: this.git.detail, action: { label: 'Try again', run: () => void this.reload() } };
    }
  }

  private sessionMessage(): PanelMessage {
    if (!this.store) return { title: 'No files edited yet', detail: 'Files the agent edits in this chat will be listed here.' };
    if (this.store.phase === 'failed') return { title: 'Could not read this chat', detail: this.store.error ?? undefined, action: { label: 'Try again', run: () => this.store?.retry() } };
    if (this.store.phase === 'loading') return { title: 'Reading this chat…' };
    return { title: 'No files edited in this chat', detail: 'Files changed by shell commands are not listed here.' };
  }

  private earlierButton(): HTMLElement {
    const button = createEl('button', 'panel-earlier btn small', this.store?.loadingEarlier ? 'Loading…' : 'Load earlier edits') as HTMLButtonElement;
    button.type = 'button';
    button.disabled = this.store?.loadingEarlier === true;
    button.onclick = () => void this.store?.loadEarlier();
    return button;
  }

  private sessionEdits(): SessionEdits {
    const edits = collectSessionEdits(this.store?.records ?? [], this.context.workspace ?? '', this.names);
    for (const seq of edits.unnamed) void this.nameEdit(seq);
    return edits;
  }

  /** The file name follows the content in a very long argument list, so the whole text is needed once. */
  private async nameEdit(seq: number): Promise<void> {
    const { sessionId } = this.context;
    if (sessionId === null) return;
    this.names.set(seq, []);
    const text = await this.host.payload(sessionId, { seq, field: 'arguments' }).then((payload) => payload.text ?? '', () => '');
    if (sessionId !== this.context.sessionId) return;
    const match = /"file_path"\s*:\s*("(?:[^"\\]|\\.)*")\s*[,}]/.exec(text);
    if (!match) return;
    this.names.set(seq, [JSON.parse(match[1]) as string]);
    this.render();
  }

  private gitRow(file: GitChangedFile): ChangeRow {
    const [mark, markTitle, tone] = MARKS[file.status];
    return {
      key: `git:${file.path}`, path: file.path, oldPath: file.oldPath, mark, markTitle, tone,
      additions: file.additions, deletions: file.deletions, openable: file.status !== 'deleted',
      load: async () => {
        const diff = await this.host.bridge.gitDiff(this.context.workspace as string, { path: file.path, oldPath: file.oldPath, status: file.status });
        if (diff.kind === 'patch') {
          const hunks = parseUnifiedDiff(diff.patch);
          const empty = file.status === 'renamed' ? 'Renamed without other changes.' : 'No text changes: the file is empty, or only its mode changed.';
          return { signature: diff.patch, draw: () => [hunks.length ? diffView(hunks) : note(empty)] };
        }
        const text = diff.kind === 'binary' ? 'Binary file.' : diff.kind === 'too-large' ? 'This diff is too large to show here.' : diff.detail;
        return { signature: text, draw: () => [note(text)] };
      },
    };
  }

  private sessionRow(file: SessionFile): ChangeRow {
    const parsed = file.edits.map((edit) => (edit.diff === null ? null : parseEngineDiff(edit.diff)));
    const known = parsed.filter((diff) => diff !== null);
    return {
      key: `chat:${file.path}`, path: file.path, oldPath: null, tone: 'mod',
      mark: String(file.edits.length), markTitle: file.edits.length === 1 ? '1 edit' : `${file.edits.length} edits`,
      additions: known.length ? known.reduce((total, diff) => total + diff.additions, 0) : null,
      deletions: known.length ? known.reduce((total, diff) => total + diff.deletions, 0) : null,
      openable: !file.outside,
      load: async () => {
        const diffs = await Promise.all(file.edits.map((edit) => this.fullDiff(edit)));
        return {
          signature: diffs.map((diff, index) => `${file.edits[index].seq}:${diff?.length ?? -1}`).join(),
          draw: () => diffs.flatMap((text, index) => {
            const diff = text === null ? null : parseEngineDiff(text);
            const view = diff?.hunks.length ? diffView(diff.hunks) : note('No preview was recorded for this edit.');
            return diffs.length > 1 ? [createEl('div', 'change-edit', `Edit ${index + 1}`), view] : [view];
          }),
        };
      },
    };
  }

  private async fullDiff(edit: SessionEdit): Promise<string | null> {
    const { sessionId } = this.context;
    if (!edit.partial || sessionId === null) return edit.diff;
    const cached = this.payloads.get(edit.seq);
    if (cached !== undefined) return cached;
    const text = await this.host.payload(sessionId, { seq: edit.seq, field: 'diff' }).then((payload) => payload.text, () => undefined);
    if (text === undefined) return edit.diff;
    this.payloads.set(edit.seq, text);
    return text;
  }

  private syncCards(rows: ChangeRow[]): HTMLElement[] {
    const wanted = new Set(rows.map((row) => row.key));
    for (const key of [...this.cards.keys()]) if (!wanted.has(key)) this.cards.delete(key);
    return rows.map((row) => {
      let card = this.cards.get(row.key);
      if (!card) {
        const open = rows.length <= OPEN_FILES && (row.additions ?? 0) + (row.deletions ?? 0) <= OPEN_LINES;
        card = { row, root: createEl('section', 'change'), header: createEl('div', 'change-head'), body: createEl('div', 'change-body'), open, signature: null, loads: 0 };
        card.root.append(card.header, card.body);
        this.cards.set(row.key, card);
        this.drawHead(card);
        if (open) void this.fill(card);
      } else {
        const changed = headSignature(card.row) !== headSignature(row);
        card.row = row;
        if (changed) this.drawHead(card);
        // Session edits only ever grow; git content is compared after every reload instead.
        if (changed && card.open && row.key.startsWith('chat:')) void this.fill(card);
      }
      return card.root;
    });
  }

  private drawHead(card: Card): void {
    const { row } = card;
    const toggle = createEl('button', 'change-toggle') as HTMLButtonElement;
    toggle.type = 'button';
    toggle.setAttribute('aria-expanded', String(card.open));
    toggle.title = row.oldPath ? `${row.oldPath} → ${row.path}` : row.path;
    const slash = row.path.lastIndexOf('/') + 1;
    const label = createEl('span', 'change-path');
    // The folder gives way first when the panel is narrow; the file name always stays readable.
    if (slash) label.append(createEl('span', 'change-dir', row.path.slice(0, slash)));
    label.append(createEl('span', 'change-name', row.path.slice(slash)));
    const mark = createEl('span', `change-mark ${row.tone}`, row.mark);
    mark.title = row.markTitle;
    toggle.append(this.host.icon('chevron-right'), mark, label, ...counts(row.additions, row.deletions));
    toggle.onclick = () => {
      card.open = !card.open;
      toggle.setAttribute('aria-expanded', String(card.open));
      card.body.hidden = !card.open;
      if (card.open) void this.fill(card);
    };
    card.body.hidden = !card.open;
    card.header.replaceChildren(toggle);
    if (row.openable) card.header.append(iconButton(this.host, 'arrow-up-right', 'Open in Files', () => this.host.openFile(row.path)));
  }

  private async fill(card: Card): Promise<void> {
    const { row } = card;
    const load = card.loads += 1;
    if (card.signature === null) card.body.replaceChildren(note('Loading…'));
    let content: Awaited<ReturnType<ChangeRow['load']>>;
    try {
      content = await row.load();
    } catch (error) {
      const text = error instanceof Error ? error.message : String(error);
      content = { signature: `error:${text}`, draw: () => [note(text)] };
    }
    if (card.loads !== load || content.signature === card.signature) return;
    card.signature = content.signature;
    card.body.replaceChildren(...content.draw());
  }
}

function headSignature(row: ChangeRow): string {
  return [row.mark, row.markTitle, row.additions, row.deletions, row.oldPath, row.openable].join('|');
}

function counts(additions: number | null, deletions: number | null): HTMLElement[] {
  const nodes: HTMLElement[] = [];
  if (additions) nodes.push(createEl('span', 'change-count add', `+${additions}`));
  if (deletions) nodes.push(createEl('span', 'change-count del', `−${deletions}`));
  return nodes;
}

function sum(rows: ChangeRow[], field: 'additions' | 'deletions'): number {
  return rows.reduce((total, row) => total + (row[field] ?? 0), 0);
}

function note(text: string): HTMLElement {
  return createEl('div', 'panel-note', text);
}

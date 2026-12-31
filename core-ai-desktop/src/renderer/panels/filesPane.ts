// The Files panel: the opened folder as a tree, with a read-only viewer beside it (or, in a narrow
// panel, in its place).
import type { DirectoryListing, FileEntry, FilePreview, FileSearchResult } from '../../shared/workspaceFiles';
import { createEl } from '../chat/transcriptView';
import { coalesced, copyFilePath, iconButton, messageView, type PanelContext, type PanelHost } from './panelHost';

const SEARCH_DELAY_MS = 150;
const EVENT_DELAY_MS = 800;
/** Highlighting a very long file blocks the window for longer than the colors are worth. */
const MAX_HIGHLIGHT = 200_000;
const MARKDOWN = /\.(?:md|markdown)$/i;

export class FilesPane {
  readonly root = createEl('div', 'dock-panel files-pane');
  private readonly search = createEl('input', 'files-search-input') as HTMLInputElement;
  private readonly tree = createEl('div', 'files-tree');
  private readonly viewer = createEl('div', 'files-viewer');
  private readonly folders = new Map<string, DirectoryListing>();
  private readonly expanded = new Set<string>();
  private readonly reload = coalesced(() => this.load());

  private context: PanelContext = { workspace: null, sessionId: null, restricted: false };
  private visible = false;
  private selected: string | null = null;
  private preview: FilePreview | null = null;
  private source = false;
  /** What the tree on screen was drawn from, so a refresh that finds nothing new leaves it alone. */
  private drawn = '';
  private found: FileSearchResult | null = null;
  private searchTimer: ReturnType<typeof setTimeout> | null = null;
  private eventTimer: ReturnType<typeof setTimeout> | null = null;
  private imageViewer: { destroy(): void } | null = null;

  constructor(private readonly host: PanelHost) {
    this.root.hidden = true;
    this.search.type = 'text';
    this.search.placeholder = 'Find a file';
    this.search.spellcheck = false;
    this.search.setAttribute('aria-label', 'Find a file by name');
    this.search.oninput = () => this.scheduleSearch();
    this.search.onkeydown = (event) => this.onSearchKey(event);
    const box = createEl('label', 'files-search');
    box.append(host.icon('search'), this.search);
    const bar = createEl('div', 'panel-bar');
    bar.append(box, iconButton(host, 'refresh', 'Refresh', () => void this.reload()));
    this.tree.setAttribute('role', 'tree');
    this.tree.setAttribute('aria-label', 'Files');
    this.tree.onkeydown = (event) => this.onTreeKey(event);
    const side = createEl('div', 'files-side');
    side.append(bar, this.tree);
    this.root.append(side, this.viewer);
  }

  show(context: PanelContext): void {
    const moved = context.workspace !== this.context.workspace;
    const entered = !this.visible;
    this.context = context;
    this.visible = true;
    this.root.hidden = false;
    if (moved) this.reset();
    if (moved || entered) {
      this.render();
      void this.reload();
    }
  }

  hide(): void {
    this.visible = false;
    this.root.hidden = true;
  }

  invalidate(): void {
    if (!this.visible || this.eventTimer !== null) return;
    this.eventTimer = setTimeout(() => {
      this.eventTimer = null;
      if (this.visible) void this.reload();
    }, EVENT_DELAY_MS);
  }

  /** Shows a file and unfolds the folders it is in. */
  async open(path: string): Promise<void> {
    const parts = path.split('/').slice(0, -1);
    for (let depth = 1; depth <= parts.length; depth += 1) this.expanded.add(parts.slice(0, depth).join('/'));
    if (this.selected !== path) {
      this.selected = path;
      this.preview = null;
      this.source = false;
    }
    this.render();
    await this.reload();
    this.tree.querySelector('.files-row.selected')?.scrollIntoView({ block: 'nearest' });
  }

  private reset(): void {
    this.imageViewer?.destroy();
    this.imageViewer = null;
    this.folders.clear();
    this.expanded.clear();
    this.drawn = '';
    this.selected = null;
    this.preview = null;
    this.source = false;
    this.found = null;
    this.search.value = '';
  }

  private async load(): Promise<void> {
    const { workspace } = this.context;
    if (!workspace) return;
    const listed = ['', ...this.expanded];
    const file = this.selected;
    const [listings, preview] = await Promise.all([
      Promise.all(listed.map((directory) => this.host.bridge.filesList(workspace, directory).catch(asFailure))),
      file ? this.host.bridge.filesRead(workspace, file).catch((error): FilePreview => ({ kind: 'missing', detail: String(error) })) : null,
    ]);
    if (workspace !== this.context.workspace) return;
    listed.forEach((directory, index) => this.folders.set(directory, listings[index]));
    const drawn = JSON.stringify([listed, listings]);
    if (drawn !== this.drawn) {
      this.drawn = drawn;
      this.renderTree();
    }
    if (file !== this.selected || !preview) return;
    // Drawing again would lose the reading position, so an unchanged file is left alone.
    if (this.preview && versionOf(this.preview) === versionOf(preview)) return;
    this.preview = preview;
    this.renderViewer();
  }

  private render(): void {
    this.root.classList.toggle('has-file', this.selected !== null);
    this.renderTree();
    this.renderViewer();
  }

  private select(entry: Pick<FileEntry, 'path'>): void {
    this.selected = entry.path;
    this.preview = null;
    this.source = false;
    this.render();
    void this.reload();
  }

  private toggle(path: string): void {
    if (this.expanded.has(path)) {
      this.expanded.delete(path);
      this.renderTree();
      return;
    }
    this.expanded.add(path);
    this.renderTree();
    void this.reload();
  }

  // --- tree and search results

  private renderTree(): void {
    const top = this.tree.scrollTop;
    const focused = this.tree.contains(document.activeElement) ? (document.activeElement as HTMLElement).dataset.path : undefined;
    const rows = this.found ? this.resultRows(this.found) : this.folderRows('', 0);
    this.tree.replaceChildren(...rows);
    this.tree.scrollTop = top;
    if (focused !== undefined) this.rowOf(focused)?.focus({ preventScroll: true });
  }

  private folderRows(directory: string, depth: number): HTMLElement[] {
    const listing = this.folders.get(directory);
    if (!this.context.workspace) return [messageView({ title: 'No folder is open' })];
    if (!listing) return [this.remark('Loading…', depth)];
    if (!listing.ok) return [this.remark(listing.error, depth)];
    if (!listing.entries.length) return [this.remark(depth ? 'Empty' : 'This folder is empty', depth)];
    const rows = listing.entries.flatMap((entry) => {
      const row = this.row(entry, entry.name, depth);
      return entry.kind === 'dir' && this.expanded.has(entry.path) && !entry.outside ? [row, ...this.folderRows(entry.path, depth + 1)] : [row];
    });
    if (listing.truncated) rows.push(this.remark(`Only the first ${listing.entries.length} entries are listed`, depth));
    return rows;
  }

  private resultRows(result: FileSearchResult): HTMLElement[] {
    if (!result.paths.length) return [this.remark('No matching files', 0)];
    const rows = result.paths.map((path) => {
      const slash = path.lastIndexOf('/');
      const row = this.row({ name: path.slice(slash + 1), path, kind: 'file', outside: false }, path.slice(slash + 1), 0);
      if (slash > 0) row.append(createEl('span', 'files-folder', path.slice(0, slash)));
      return row;
    });
    if (result.truncated) rows.push(this.remark('More files match. Type more to narrow it down.', 0));
    return rows;
  }

  private row(entry: FileEntry, label: string, depth: number): HTMLElement {
    const folder = entry.kind === 'dir';
    const open = folder && this.expanded.has(entry.path);
    const row = createEl('button', `files-row${entry.path === this.selected ? ' selected' : ''}`) as HTMLButtonElement;
    row.type = 'button';
    row.dataset.path = entry.path;
    row.style.setProperty('--depth', String(depth));
    row.setAttribute('role', 'treeitem');
    row.setAttribute('aria-level', String(depth + 1));
    if (folder) row.setAttribute('aria-expanded', String(open));
    row.title = entry.outside ? `${entry.path} (link to a place outside this folder)` : entry.path;
    row.disabled = entry.outside;
    const chevron = createEl('span', 'files-chevron');
    if (folder) chevron.append(this.host.icon('chevron-right'));
    row.append(chevron, this.host.icon(folder ? 'folder' : 'file'), createEl('span', 'files-name', label));
    row.onclick = () => (folder ? this.toggle(entry.path) : this.select(entry));
    return row;
  }

  private remark(text: string, depth: number): HTMLElement {
    const node = createEl('div', 'files-remark', text);
    node.style.setProperty('--depth', String(depth));
    return node;
  }

  private rowOf(path: string): HTMLButtonElement | null {
    return [...this.tree.querySelectorAll<HTMLButtonElement>('.files-row')].find((row) => row.dataset.path === path) ?? null;
  }

  private onTreeKey(event: KeyboardEvent): void {
    const rows = [...this.tree.querySelectorAll<HTMLButtonElement>('.files-row:not(:disabled)')];
    const index = rows.indexOf(document.activeElement as HTMLButtonElement);
    if (index < 0 || event.metaKey || event.ctrlKey || event.altKey) return;
    const row = rows[index];
    const path = row.dataset.path as string;
    const open = row.getAttribute('aria-expanded');
    if (event.key === 'ArrowDown') rows[index + 1]?.focus();
    else if (event.key === 'ArrowUp') (rows[index - 1] ?? this.search).focus();
    else if (event.key === 'ArrowRight' && open === 'false') this.toggle(path);
    else if (event.key === 'ArrowLeft' && open === 'true') this.toggle(path);
    else if (event.key === 'ArrowLeft') this.rowOf(path.slice(0, Math.max(0, path.lastIndexOf('/'))))?.focus();
    else return;
    event.preventDefault();
  }

  private onSearchKey(event: KeyboardEvent): void {
    if (event.isComposing) return;
    const first = this.tree.querySelector<HTMLButtonElement>('.files-row:not(:disabled)');
    if (event.key === 'ArrowDown') first?.focus();
    else if (event.key === 'Enter' && this.found) first?.click();
    else if (event.key === 'Escape' && this.search.value) {
      this.search.value = '';
      this.scheduleSearch();
    } else return;
    event.preventDefault();
  }

  private scheduleSearch(): void {
    if (this.searchTimer !== null) clearTimeout(this.searchTimer);
    const query = this.search.value.trim();
    if (!query) {
      this.found = null;
      this.renderTree();
      return;
    }
    this.searchTimer = setTimeout(async () => {
      const { workspace } = this.context;
      if (!workspace) return;
      const result = await this.host.bridge.filesSearch(workspace, query).catch(() => ({ paths: [], truncated: false }));
      if (workspace !== this.context.workspace || query !== this.search.value.trim()) return;
      this.found = result;
      this.tree.scrollTop = 0;
      this.renderTree();
    }, SEARCH_DELAY_MS);
  }

  // --- viewer

  private renderViewer(): void {
    this.imageViewer?.destroy();
    this.imageViewer = null;
    const { selected: path, preview } = this;
    if (path === null) {
      this.viewer.replaceChildren(messageView({ title: 'Select a file to view it' }));
      return;
    }
    const workspace = this.context.workspace as string;
    const head = createEl('div', 'panel-bar files-head');
    const back = iconButton(this.host, 'arrow-left', 'Back to the file list', () => {
      this.selected = null;
      this.preview = null;
      this.render();
    });
    back.classList.add('files-back');
    const title = createEl('div', 'files-title', path);
    title.title = path;
    head.append(back, title);
    const markdown = preview?.kind === 'text' && MARKDOWN.test(path);
    if (markdown) {
      const toggle = createEl('button', 'dock-action-pill', this.source ? 'Preview' : 'Source') as HTMLButtonElement;
      toggle.type = 'button';
      toggle.onclick = () => {
        this.source = !this.source;
        this.renderViewer();
      };
      head.append(toggle);
    }
    head.append(
      iconButton(this.host, 'compose', 'Mention in chat', () => this.host.mentionFile(path)),
      iconButton(this.host, 'copy', 'Copy file path', () => void copyFilePath(this.host, workspace, path)),
      iconButton(this.host, 'arrow-up-right', 'Reveal in folder', () => void this.host.bridge.revealPath(workspace, path)),
    );
    const body = createEl('div', preview?.kind === 'image' ? 'files-body files-body-image' : 'files-body');
    body.append(...this.previewNodes(path, preview, markdown));
    this.viewer.replaceChildren(head, body);
  }

  private previewNodes(path: string, preview: FilePreview | null, markdown: boolean): HTMLElement[] {
    if (!preview) return [messageView({ title: 'Loading…' })];
    switch (preview.kind) {
      case 'image': {
        const workspace = this.context.workspace;
        if (workspace && this.host.renderImageViewer) {
          const name = path.split(/[\\/]/).pop() || path;
          const viewer = this.host.renderImageViewer({ src: preview.dataUrl, name, workspace, relativePath: path });
          this.imageViewer = viewer;
          return [viewer.root];
        }
        const image = createEl('img', 'files-image') as HTMLImageElement;
        image.src = preview.dataUrl;
        image.alt = path;
        return [image];
      }
      case 'text': {
        const nodes: HTMLElement[] = [];
        if (preview.truncated) nodes.push(createEl('div', 'panel-note', 'This file is large. Only its beginning is shown.'));
        if (!preview.text) nodes.push(messageView({ title: 'This file is empty' }));
        else if (markdown && !this.source) {
          const body = createEl('div', 'files-markdown md-body');
          this.host.renderMarkdown(body, preview.text);
          nodes.push(body);
        } else nodes.push(this.code(path, preview.text));
        return nodes;
      }
      case 'missing':
        return [messageView({ title: 'Could not open this file', detail: preview.detail })];
      default:
        return [messageView({
          title: preview.kind === 'binary' ? 'No preview for this file type' : 'This file is too large to preview',
          detail: 'Reveal it in its folder to open it with another app.',
        })];
    }
  }

  private code(path: string, text: string): HTMLElement {
    const lines = text.replace(/\n$/, '').split('\n').length;
    const root = createEl('div', 'files-code');
    const gutter = createEl('pre', 'files-gutter', Array.from({ length: lines }, (_, index) => index + 1).join('\n'));
    gutter.setAttribute('aria-hidden', 'true');
    const code = createEl('code', 'hljs');
    const html = text.length <= MAX_HIGHLIGHT ? this.host.highlight(text, path) : null;
    if (html === null) code.textContent = text;
    else code.innerHTML = html;
    const pre = createEl('pre', 'files-text');
    pre.append(code);
    root.append(gutter, pre);
    return root;
  }
}

function versionOf(preview: FilePreview): string {
  return preview.kind === 'missing' ? `missing:${preview.detail}` : `${preview.kind}:${preview.version}`;
}

function asFailure(error: unknown): DirectoryListing {
  return { ok: false, error: error instanceof Error ? error.message : String(error) };
}

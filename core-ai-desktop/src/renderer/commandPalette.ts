/**
 * Global Command Palette (Cmd/Ctrl+K) for instant keyboard navigation across sessions, cloud
 * conversations, workspaces, panels, and studio themes.
 */
export interface CommandPaletteItem {
  id: string;
  group: string;
  label: string;
  meta?: string;
  keywords?: string;
  action: () => void | Promise<void>;
}

let overlayEl: HTMLElement | null = null;
let inputEl: HTMLInputElement | null = null;
let listEl: HTMLElement | null = null;
let allItems: CommandPaletteItem[] = [];
let filteredItems: CommandPaletteItem[] = [];
let selectedIndex = 0;
let closeHook: (() => void) | null = null;
let disposeGlobalKey: (() => void) | null = null;
let previouslyFocused: HTMLElement | null = null;

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

export function isCommandPaletteOpen(): boolean {
  return overlayEl !== null;
}

export function closeCommandPalette(): void {
  const hook = closeHook;
  const restore = previouslyFocused;
  closeHook = null;
  previouslyFocused = null;
  disposeGlobalKey?.();
  disposeGlobalKey = null;
  overlayEl?.remove();
  overlayEl = null;
  inputEl = null;
  listEl = null;
  allItems = [];
  filteredItems = [];
  selectedIndex = 0;
  hook?.();
  if (restore && restore.isConnected) restore.focus();
}

function updateSelectedRow(): void {
  if (!listEl) return;
  const rows = listEl.querySelectorAll<HTMLElement>('.cmdk-item');
  rows.forEach((node, index) => node.classList.toggle('selected', index === selectedIndex));
  rows[selectedIndex]?.scrollIntoView({ block: 'nearest' });
}

function executeSelected(): void {
  const item = filteredItems[selectedIndex];
  if (!item) return;
  closeCommandPalette();
  void item.action();
}

function renderList(): void {
  if (!listEl) return;
  const query = (inputEl?.value ?? '').trim().toLowerCase();
  filteredItems = query
    ? allItems.filter((item) => {
        const haystack = `${item.label} ${item.meta ?? ''} ${item.group} ${item.keywords ?? ''}`.toLowerCase();
        return query.split(/\s+/).every((part) => haystack.includes(part));
      })
    : allItems.slice(0, 40);

  if (selectedIndex >= filteredItems.length) selectedIndex = Math.max(0, filteredItems.length - 1);
  listEl.replaceChildren();

  if (!filteredItems.length) {
    listEl.append(el('div', 'cmdk-empty', 'No matching sessions, panels, or commands.'));
    return;
  }

  let lastGroup = '';
  filteredItems.forEach((item, index) => {
    if (item.group !== lastGroup) {
      lastGroup = item.group;
      listEl!.append(el('div', 'cmdk-group', item.group));
    }
    const row = el('button', `cmdk-item${index === selectedIndex ? ' selected' : ''}`) as HTMLButtonElement;
    row.type = 'button';
    row.append(el('span', 'cmdk-item-label', item.label));
    if (item.meta) row.append(el('span', 'cmdk-item-meta', item.meta));
    row.onmouseenter = () => {
      if (selectedIndex === index) return;
      selectedIndex = index;
      const rows = listEl?.querySelectorAll('.cmdk-item');
      rows?.forEach((node, i) => node.classList.toggle('selected', i === selectedIndex));
    };
    row.onclick = () => {
      selectedIndex = index;
      executeSelected();
    };
    listEl!.append(row);
  });

  const active = listEl.querySelector('.cmdk-item.selected') as HTMLElement | null;
  active?.scrollIntoView({ block: 'nearest' });
}

export function openCommandPalette(
  items: CommandPaletteItem[],
  hooks?: { onOpen?: () => void; onClose?: () => void },
): void {
  if (overlayEl) {
    closeCommandPalette();
    return;
  }
  allItems = items;
  selectedIndex = 0;
  previouslyFocused = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  closeHook = hooks?.onClose ?? null;
  hooks?.onOpen?.();

  const overlay = el('div', 'cmdk-overlay');
  const dialog = el('div', 'cmdk-dialog');
  dialog.setAttribute('role', 'dialog');
  dialog.setAttribute('aria-label', 'Command palette');

  const header = el('div', 'cmdk-head');
  const input = el('input', 'cmdk-input') as HTMLInputElement;
  input.type = 'text';
  input.placeholder = 'Search sessions, cloud agents, panels, themes, or actions…';
  input.oninput = () => {
    selectedIndex = 0;
    renderList();
  };
  input.onkeydown = (event) => {
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      if (filteredItems.length) {
        selectedIndex = (selectedIndex + 1) % filteredItems.length;
        updateSelectedRow();
      }
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      if (filteredItems.length) {
        selectedIndex = (selectedIndex - 1 + filteredItems.length) % filteredItems.length;
        updateSelectedRow();
      }
    } else if (event.key === 'Enter') {
      event.preventDefault();
      executeSelected();
    } else if (event.key === 'Escape') {
      event.preventDefault();
      closeCommandPalette();
    }
  };
  header.append(input, el('span', 'cmdk-kbd', 'ESC'));

  const list = el('div', 'cmdk-list');
  const footer = el('div', 'cmdk-foot', '↑ ↓ Move  ·  ↵ Open  ·  ESC Close');

  dialog.append(header, list, footer);
  overlay.append(dialog);
  overlay.onclick = (event) => {
    if (event.target === overlay) closeCommandPalette();
  };

  overlayEl = overlay;
  inputEl = input;
  listEl = list;
  const onDocKey = (event: KeyboardEvent) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      closeCommandPalette();
    }
  };
  document.addEventListener('keydown', onDocKey);
  disposeGlobalKey = () => document.removeEventListener('keydown', onDocKey);
  document.body.append(overlay);
  renderList();
  input.focus();
}

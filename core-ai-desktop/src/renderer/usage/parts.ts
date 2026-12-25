// Building blocks shared by the cards of the Usage page.
import { formatPercent, formatUsd, totalTokens, type UsageTotals } from '../../shared/usage';

type TokenCounts = Pick<UsageTotals, 'inputTokens' | 'outputTokens' | 'cachedTokens'>;

export function dataTable(headers: string[], rows: Array<Array<string | HTMLElement>>, classes: string[] = []): HTMLElement {
  const wrap = el('div', 'usage-table-wrap');
  const table = el('table', ['usage-table', ...classes].join(' '));
  const head = el('tr');
  for (const header of headers) head.append(el('th', undefined, header));
  const body = el('tbody');
  for (const cells of rows) {
    const row = el('tr');
    for (const cell of cells) {
      const slot = el('td');
      slot.append(cell);
      row.append(slot);
    }
    body.append(row);
  }
  const header = el('thead');
  header.append(head);
  table.append(header, body);
  wrap.append(table);
  return wrap;
}

export function segmented<T extends string>(label: string, options: Array<[T, string]>, active: T, pick: (value: T) => void): HTMLElement {
  const group = el('div', 'segmented');
  group.setAttribute('role', 'group');
  group.setAttribute('aria-label', label);
  for (const [value, text] of options) {
    const button = el('button', value === active ? 'active' : undefined, text);
    button.type = 'button';
    button.setAttribute('aria-pressed', String(value === active));
    button.onclick = () => {
      if (value !== active) pick(value);
    };
    group.append(button);
  }
  return group;
}

/** Redrawing replaces the control that was just used; put keyboard focus back on its successor. */
export function keepFocus(container: HTMLElement, redraw: () => void): void {
  const controls = (): HTMLElement[] => [...container.querySelectorAll<HTMLElement>('button, select, [tabindex]')];
  const index = document.activeElement instanceof HTMLElement ? controls().indexOf(document.activeElement) : -1;
  redraw();
  if (index >= 0) controls()[index]?.focus({ preventScroll: true });
}

export function cardHead(title: string, control: HTMLElement): HTMLElement {
  const head = el('div', 'usage-card-head');
  head.append(el('h3', undefined, title), control);
  return head;
}

export function moreButton(text: string, action: () => void): HTMLElement {
  const button = el('button', 'btn small usage-more', text);
  button.type = 'button';
  button.onclick = action;
  return button;
}

export function stacked(primary: string, secondary: string | null): HTMLElement {
  const root = el('div', 'usage-stacked');
  const main = el('span', undefined, primary);
  main.title = primary;
  root.append(main);
  if (secondary) root.append(el('small', undefined, secondary));
  return root;
}

export function cachedShare(row: TokenCounts): string {
  return row.inputTokens > 0 ? formatPercent(Math.min(1, row.cachedTokens / row.inputTokens)) : '—';
}

/** Zero cost with tokens spent means the model has no price, which is not the same as free. */
export function costText(row: Pick<UsageTotals, 'costUsd' | 'inputTokens' | 'outputTokens'>): string {
  return row.costUsd === 0 && totalTokens(row) > 0 ? '—' : formatUsd(row.costUsd);
}

export function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string, text?: string): HTMLElementTagNameMap[K] {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

/** A name with its share of the whole, as text and as a bar. */
export function shareCell(name: string, tokens: number, total: number, title?: string): HTMLElement {
  const root = el('div', 'usage-share');
  const label = el('span', 'usage-share-name', name);
  label.title = title ?? name;
  const share = total > 0 ? tokens / total : 0;
  const track = el('span', 'usage-share-track');
  const fill = el('i');
  fill.style.width = `${share * 100}%`;
  track.append(fill);
  root.append(label, el('span', 'usage-share-value', total > 0 ? formatPercent(share) : '—'), track);
  return root;
}

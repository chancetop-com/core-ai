import { createEl } from '../chat/transcriptView';
import type { DiffHunk, DiffLine } from './diffModel';

/** Enough for almost every change; a longer one is drawn on request so opening it stays instant. */
const FIRST_LINES = 600;
const SIGN: Record<DiffLine['kind'], string> = { add: '+', del: '-', context: ' ', note: '' };

export function diffView(hunks: DiffHunk[]): HTMLElement {
  const root = createEl('div', 'diff');
  const total = hunks.reduce((sum, hunk) => sum + hunk.lines.length, 0);
  const draw = (limit: number): void => {
    const table = createEl('div', 'diff-lines');
    let left = limit;
    for (const [index, hunk] of hunks.entries()) {
      if (left <= 0) break;
      if (index > 0 || hunk.context) table.append(createEl('div', 'diff-gap', `⋯ ${hunk.context}`.trimEnd()));
      for (const line of hunk.lines.slice(0, left)) table.append(lineView(line));
      left -= hunk.lines.length;
    }
    root.replaceChildren(table);
    if (total <= limit) return;
    const more = createEl('button', 'diff-more', `Show ${total - limit} more lines`) as HTMLButtonElement;
    more.type = 'button';
    more.onclick = () => draw(Infinity);
    root.append(more);
  };
  draw(FIRST_LINES);
  return root;
}

function lineView(line: DiffLine): HTMLElement {
  if (line.kind === 'note') return createEl('div', 'diff-note', line.text);
  const row = createEl('div', `diff-line ${line.kind}`);
  const number = createEl('span', 'diff-number', String(line.newLine ?? line.oldLine ?? ''));
  number.setAttribute('aria-hidden', 'true');
  row.append(number, createEl('span', 'diff-sign', SIGN[line.kind]), createEl('span', 'diff-text', line.text));
  return row;
}

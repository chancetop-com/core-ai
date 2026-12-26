// One line-by-line shape for the two diffs the Changes panel shows: git's unified patches, and the
// compact preview the engine records with every edit.

export type DiffLineKind = 'context' | 'add' | 'del' | 'note';

export interface DiffLine {
  kind: DiffLineKind;
  oldLine: number | null;
  newLine: number | null;
  text: string;
}

export interface DiffHunk {
  /** What git prints after the line numbers, usually the enclosing function. */
  context: string;
  lines: DiffLine[];
}

const HUNK = /^@@+ -(\d+)(?:,(\d+))? .*?\+(\d+)(?:,(\d+))? @@+ ?(.*)$/;

export function parseUnifiedDiff(patch: string): DiffHunk[] {
  const hunks: DiffHunk[] = [];
  let hunk: DiffHunk | null = null;
  let oldLine = 0;
  let newLine = 0;
  let oldLeft = 0;
  let newLeft = 0;
  for (const raw of patch.split('\n')) {
    // The counts in the header decide where a hunk ends: a removed line may itself look like a header.
    if (hunk && (oldLeft > 0 || newLeft > 0)) {
      const text = raw.slice(1).replace(/\r$/, '');
      if (raw[0] === '+') {
        hunk.lines.push({ kind: 'add', oldLine: null, newLine, text });
        newLine += 1;
        newLeft -= 1;
      } else if (raw[0] === '-') {
        hunk.lines.push({ kind: 'del', oldLine, newLine: null, text });
        oldLine += 1;
        oldLeft -= 1;
      } else if (raw[0] === '\\') {
        hunk.lines.push(note(raw.slice(2)));
      } else {
        hunk.lines.push({ kind: 'context', oldLine, newLine, text });
        oldLine += 1;
        newLine += 1;
        oldLeft -= 1;
        newLeft -= 1;
      }
      continue;
    }
    const header = HUNK.exec(raw);
    if (header) {
      oldLine = Number(header[1]);
      oldLeft = Number(header[2] ?? 1);
      newLine = Number(header[3]);
      newLeft = Number(header[4] ?? 1);
      hunk = { context: header[5], lines: [] };
      hunks.push(hunk);
    } else if (hunk && raw.startsWith('\\ ')) hunk.lines.push(note(raw.slice(2)));
  }
  return hunks;
}

export interface EngineDiff {
  additions: number;
  deletions: number;
  hunks: DiffHunk[];
}

/** `+2,-1` followed by one `<tag><line>\t<content>` per line; line 0 marks a remark such as "… (12 more lines)". */
export function parseEngineDiff(diff: string): EngineDiff | null {
  const rows = diff.split('\n');
  const header = /^\+(\d+),-(\d+)$/.exec(rows[0]);
  if (!header) return null;
  const hunks: DiffHunk[] = [];
  let hunk: DiffHunk | null = null;
  let nextLine: number | null = null;
  for (const row of rows.slice(1)) {
    const match = /^([ +-])(\d+)\t([\s\S]*)$/.exec(row);
    if (!match) continue;
    const line = Number(match[2]);
    const text = match[3].replace(/\r$/, '');
    // Only unchanged lines are numbered continuously, so a gap between them starts a new hunk.
    if (!hunk || (match[1] === ' ' && line > 0 && nextLine !== null && line > nextLine)) {
      hunk = { context: '', lines: [] };
      hunks.push(hunk);
    }
    if (line === 0) hunk.lines.push(note(text));
    else if (match[1] === '-') hunk.lines.push({ kind: 'del', oldLine: line, newLine: null, text });
    else {
      hunk.lines.push({ kind: match[1] === '+' ? 'add' : 'context', oldLine: null, newLine: line, text });
      nextLine = line + 1;
    }
  }
  return { additions: Number(header[1]), deletions: Number(header[2]), hunks };
}

function note(text: string): DiffLine {
  return { kind: 'note', oldLine: null, newLine: null, text };
}

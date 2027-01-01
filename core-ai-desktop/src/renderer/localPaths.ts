// Pure helpers for markdown that points at files inside the workspace. Generated-image markdown reaches
// the renderer as an absolute path (`C:\ws\out\x.png`) or as the workspace-relative form the
// submit_artifacts tool reports back (`out/x.png`); both map to the workspace-relative key that
// coreai-artifact:// serves. Anything else — http(s), data:, another drive, a `..` escape — is rejected.

/** marked percent-encodes a Windows path's backslashes (`C:\…` becomes `C:%5C…`); decode before matching. */
export function decodePathRef(value: string): string {
  try {
    return decodeURIComponent(value);
  } catch {
    return value;
  }
}

/**
 * Punctuation markdown lets a backslash escape — marked unescapes `\X` to `X` inside a link destination.
 * Parentheses are deliberately absent: marked also uses that escape to balance them, so doubling the
 * backslash would turn `x\(y` into an unclosed group and the whole link would stop parsing.
 */
const ESCAPABLE = new Set([
  '!', '"', '#', '$', '%', '&', "'", '*', '+', ',', '-', '.', '/', ':', ';',
  '<', '=', '>', '?', '@', '[', ']', '^', '_', '`', '{', '|', '}', '~',
]);

const FENCE = /^ {0,3}(`{3,}|~{3,})/;
const INDENTED_CODE = /^(?: {4}|\t)/;
const DEFINITION = /^( {0,3}\[[^\]\n]*\]:[ \t]*)(<[^>\n]*>|\S+)/;

/**
 * marked unescapes `\X` inside a link destination for every punctuation X it treats as escapable, so a
 * Windows path silently loses the separator in front of a segment that starts with punctuation:
 * `D:\ws\.core-ai\x.png` tokenizes as `D:\ws.core-ai\x.png`, which resolves to nothing and renders as a
 * broken image. Doubling that backslash makes marked's own unescape restore the original path. Only
 * destinations are rewritten — fenced blocks, indented code and code spans keep their literal text.
 */
export function protectDestinationBackslashes(markdown: string): string {
  if (!markdown.includes('\\')) return markdown;
  const lines = markdown.split('\n');
  let fence: string | null = null;
  let indented = false;
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index];
    const marker = FENCE.exec(line)?.[1] ?? null;
    if (fence) {
      if (marker && marker[0] === fence[0] && marker.length >= fence.length && line.trim().length === marker.length) fence = null;
      continue;
    }
    if (marker) {
      fence = marker;
      continue;
    }
    if (indented) {
      if (line.trim() === '' || INDENTED_CODE.test(line)) continue;
      indented = false;
    } else if (INDENTED_CODE.test(line) && (index === 0 || lines[index - 1].trim() === '')) {
      indented = true;
      continue;
    }
    lines[index] = protectLineDestinations(line);
  }
  return lines.join('\n');
}

function protectLineDestinations(line: string): string {
  const definition = DEFINITION.exec(line);
  if (definition) {
    return definition[1] + protectDestination(definition[2]) + line.slice(definition[0].length);
  }
  let out = '';
  let index = 0;
  while (index < line.length) {
    const char = line[index];
    if (char === '`') {
      const run = backtickRun(line, index);
      const close = closingBackticks(line, run, index + run.length);
      const end = close < 0 ? index + run.length : close + run.length;
      out += line.slice(index, end);
      index = end;
      continue;
    }
    if (char === ']' && line[index + 1] === '(') {
      const end = destinationEnd(line, index + 2);
      if (end >= 0) {
        out += `](${protectDestination(line.slice(index + 2, end))})`;
        index = end + 1;
        continue;
      }
    }
    out += char;
    index += 1;
  }
  return out;
}

/** Index of the `)` that closes the destination opened at `start`, or -1 when the line never closes it. */
function destinationEnd(line: string, start: number): number {
  let depth = 0;
  for (let index = start; index < line.length; index += 1) {
    const char = line[index];
    if (char === '\\') index += 1;
    else if (char === '(') depth += 1;
    else if (char === ')') {
      if (depth === 0) return index;
      depth -= 1;
    }
  }
  return -1;
}

/** Rewrites the destination part of `](…)`; a title after it, and `<…>` wrapping, are left in place. */
function protectDestination(span: string): string {
  const leading = /^\s*/.exec(span)?.[0] ?? '';
  const rest = span.slice(leading.length);
  if (rest.startsWith('<')) {
    const close = rest.indexOf('>');
    if (close < 0) return span;
    return `${leading}<${doubleEscapableBackslashes(rest.slice(1, close))}${rest.slice(close)}`;
  }
  const end = destinationTokenEnd(rest);
  return leading + doubleEscapableBackslashes(rest.slice(0, end)) + rest.slice(end);
}

/** A bare destination ends at the first unescaped whitespace; `D:\my\ dir\x.png` keeps its escaped space. */
function destinationTokenEnd(text: string): number {
  for (let index = 0; index < text.length; index += 1) {
    const char = text[index];
    if (char === '\\') index += 1;
    else if (/\s/.test(char)) return index;
  }
  return text.length;
}

function doubleEscapableBackslashes(text: string): string {
  let out = '';
  for (let index = 0; index < text.length; index += 1) {
    const char = text[index];
    if (char !== '\\' || index + 1 >= text.length) {
      out += char;
      continue;
    }
    const next = text[index + 1];
    // `\\` is already an escaped backslash and marked keeps one of the two; only a lone one is at risk.
    if (next === '\\') {
      out += '\\\\';
      index += 1;
    } else if (ESCAPABLE.has(next)) {
      out += `\\\\${next}`;
      index += 1;
    } else {
      out += char;
    }
  }
  return out;
}

function backtickRun(line: string, index: number): string {
  let end = index;
  while (line[end] === '`') end += 1;
  return line.slice(index, end);
}

function closingBackticks(line: string, run: string, from: number): number {
  let at = line.indexOf(run, from);
  while (at >= 0) {
    if (line[at - 1] !== '`' && line[at + run.length] !== '`') return at;
    at = line.indexOf(run, at + 1);
  }
  return -1;
}

export function workspaceRelativePath(workspace: string | null, value: string | null): string | null {
  if (!workspace || !value) return null;
  const root = slashes(workspace).replace(/\/+$/, '');
  if (!root) return null;
  const ref = stripFileScheme(slashes(value.trim()));
  if (!ref) return null;
  let relative: string;
  if (ref.toLowerCase().startsWith(`${root.toLowerCase()}/`)) {
    relative = ref.slice(root.length + 1);
  } else if (isWorkspaceRelative(ref)) {
    relative = ref;
  } else {
    return null;
  }
  return normalizeRelative(relative);
}

/**
 * Workspace-relative path a markdown link points at when it names a local file — `file:///D:/ws/x.md`,
 * `D:\ws\x.md` or `docs/x.md` — after decoding what marked percent-encodes (`%20`, `%5C`). A `#L10` /
 * `#section` fragment or a `?query` is dropped before matching: the link opens that file, not a
 * different name. Web links, other schemes and paths outside the workspace return null.
 */
export function localFileLinkPath(workspace: string | null, value: string | null): string | null {
  if (!workspace || !value) return null;
  const trimmed = value.trim();
  const suffix = trimmed.search(/[?#]/);
  return workspaceRelativePath(workspace, decodePathRef(suffix < 0 ? trimmed : trimmed.slice(0, suffix)));
}

const SCHEME = /^[a-zA-Z][a-zA-Z0-9+.-]*:/;

/**
 * A bare relative path (`out/x.png`, `./out/x.png`). A URL scheme disqualifies it, which also rejects
 * another drive's absolute path; `/` rejects POSIX absolutes, UNC shares and root-relative `\out\x`;
 * `#`/`?` are in-page refs, not files.
 */
function isWorkspaceRelative(ref: string): boolean {
  return !SCHEME.test(ref) && !ref.startsWith('/') && !ref.startsWith('#') && !ref.startsWith('?');
}

/** `file:///D:/ws/x.png` is a local path too; `/D:/…` loses the slash the URL form adds before the drive. */
function stripFileScheme(ref: string): string {
  const match = /^file:(\/\/)?(.*)$/i.exec(ref);
  if (!match) return ref;
  return /^\/[a-zA-Z]:\//.test(match[2]) ? match[2].slice(1) : match[2];
}

function normalizeRelative(relative: string): string | null {
  const segments: string[] = [];
  for (const segment of relative.split('/')) {
    if (!segment || segment === '.') continue;
    if (segment === '..') return null;
    segments.push(segment);
  }
  return segments.length ? segments.join('/') : null;
}

function slashes(value: string): string {
  return value.replace(/\\/g, '/');
}

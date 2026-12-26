// Read-only view of the opened folder for the Files panel.

export interface FileEntry {
  name: string;
  /** Relative to the opened folder, with forward slashes. */
  path: string;
  kind: 'dir' | 'file';
  /** A link that leaves the opened folder is listed but cannot be opened. */
  outside: boolean;
}

export type DirectoryListing =
  | { ok: true; entries: FileEntry[]; truncated: boolean }
  | { ok: false; error: string };

export type FilePreview =
  | { kind: 'text'; text: string; truncated: boolean; size: number; version: string }
  | { kind: 'image'; dataUrl: string; size: number; version: string }
  | { kind: 'binary'; size: number; version: string }
  | { kind: 'too-large'; size: number; version: string }
  | { kind: 'missing'; detail: string };

export interface FileSearchResult {
  paths: string[];
  /** More files match than are returned, or the folder is too large to index completely. */
  truncated: boolean;
}

/**
 * Best matches first: a file name that starts with the query, then one that contains it, then a path
 * that contains it. Every space-separated term has to match.
 */
export function rankPaths(paths: readonly string[], query: string, limit: number): FileSearchResult {
  const terms = query.toLowerCase().split(/\s+/).filter(Boolean);
  if (!terms.length) return { paths: [], truncated: false };
  const ranked: Array<{ path: string; score: number }> = [];
  for (const path of paths) {
    const lower = path.toLowerCase();
    if (!terms.every((term) => lower.includes(term))) continue;
    const name = lower.slice(lower.lastIndexOf('/') + 1);
    const first = terms[0];
    ranked.push({ path, score: name === first ? 0 : name.startsWith(first) ? 1 : terms.some((term) => name.includes(term)) ? 2 : 3 });
  }
  ranked.sort((left, right) => left.score - right.score
    || left.path.length - right.path.length
    || (left.path < right.path ? -1 : left.path > right.path ? 1 : 0));
  return { paths: ranked.slice(0, limit).map((entry) => entry.path), truncated: ranked.length > limit };
}

// The files one conversation edited, read back from its records. This is what the Changes panel shows
// where git cannot help: folders without a repository, and edits that were committed since.
import { workspaceRelativePath } from '../localPaths';
import { recordRef, recordText, type TranscriptRecord } from '../transcript/records';

const EDIT_TOOLS = new Set(['edit_file', 'write_file', 'hash_edit_file']);
/** These tools report a refused edit as a completed call whose text says so. */
const REFUSED = /^(?:Error|Failed|File was modified|Edit rejected)/;

export interface SessionEdit {
  seq: number;
  /** The recorded preview, or null when the tool recorded none. */
  diff: string | null;
  /** The record holds only the beginning; the rest has to be requested. */
  partial: boolean;
}

export interface SessionFile {
  /** Relative to the opened folder, or absolute for a file outside it. */
  path: string;
  outside: boolean;
  edits: SessionEdit[];
}

export interface SessionEdits {
  files: SessionFile[];
  /** Calls whose recorded arguments are cut off before the file name; their text has to be requested. */
  unnamed: number[];
}

/** `names` holds the paths found for calls that were listed as unnamed before. */
export function collectSessionEdits(records: readonly TranscriptRecord[], workspace: string, names: ReadonlyMap<number, string[]> = new Map()): SessionEdits {
  const succeeded = new Set<string>();
  for (const record of records) {
    if (record.kind !== 'tool_result' || record.status !== 'success') continue;
    if (!REFUSED.test(recordText(record, 'result') ?? '')) succeeded.add(String(record.callId));
  }
  const files = new Map<string, SessionFile>();
  const unnamed: number[] = [];
  for (const record of records) {
    if (record.kind !== 'tool_start' || !EDIT_TOOLS.has(String(record.toolName)) || !succeeded.has(String(record.callId))) continue;
    const paths = names.get(record.seq) ?? editedPaths(recordText(record, 'arguments') ?? '');
    if (!paths.length) {
      if (recordRef(record, 'arguments') && !names.has(record.seq)) unnamed.push(record.seq);
      continue;
    }
    for (const recorded of new Set(paths)) {
      const relative = workspaceRelativePath(workspace, recorded);
      const path = relative ?? recorded;
      const file = files.get(path) ?? { path, outside: relative === null, edits: [] };
      files.set(path, file);
      file.edits.push({ seq: record.seq, diff: recordText(record, 'diff') ?? null, partial: recordRef(record, 'diff') !== undefined });
    }
  }
  return { files: [...files.values()], unnamed };
}

/** Works on complete arguments and on a preview that was cut off in the middle of the JSON. */
export function editedPaths(args: string): string[] {
  try {
    const parsed = JSON.parse(args) as { file_path?: unknown; edits?: Array<{ path?: unknown }> };
    if (typeof parsed.file_path === 'string') return [parsed.file_path];
    return Array.isArray(parsed.edits) ? parsed.edits.map((edit) => edit?.path).filter((path): path is string => typeof path === 'string') : [];
  } catch {
    const match = /^\s*\{\s*"file_path"\s*:\s*("(?:[^"\\]|\\.)*")/.exec(args);
    return match ? [JSON.parse(match[1]) as string] : [];
  }
}

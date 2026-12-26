// What the Changes panel shows of a git working tree: everything that differs from the last commit,
// staged or not, limited to the opened folder.

export type GitFileStatus = 'modified' | 'added' | 'deleted' | 'renamed' | 'untracked' | 'conflicted';

export interface GitChangedFile {
  /** Relative to the opened folder, with forward slashes. */
  path: string;
  oldPath: string | null;
  status: GitFileStatus;
  /** Null when git reports no line counts: binary files, and files too large to count. */
  additions: number | null;
  deletions: number | null;
}

export type GitUnavailableReason = 'not-a-repository' | 'git-missing' | 'restricted' | 'failed';

export type GitChanges =
  | { available: true; branch: string | null; files: GitChangedFile[]; truncated: boolean }
  | { available: false; reason: GitUnavailableReason; detail?: string };

export type GitFileDiff =
  | { kind: 'patch'; patch: string }
  | { kind: 'binary' }
  | { kind: 'too-large' }
  | { kind: 'unavailable'; detail: string };

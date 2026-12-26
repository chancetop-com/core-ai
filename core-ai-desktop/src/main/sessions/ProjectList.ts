// Which projects the sidebar lists: the ones opened most recently, plus every pinned one. Taking a
// project off the list touches nothing on disk, so opening its folder again brings everything back.
import { normalizeWorkspaceKey } from '../engine/EngineSupervisor';

/** Projects kept because they were opened recently; pinned ones do not count. */
export const RECENT_PROJECT_LIMIT = 8;

export interface ProjectSettings {
  /** Most recently opened first, pinned projects included. */
  workspaces: string[];
  /** Most recently pinned first. */
  pinnedWorkspaces: string[];
  lastWorkspace: string | undefined;
}

export type StoredProjects = { workspaces?: unknown; pinnedWorkspaces?: unknown; lastWorkspace?: unknown };

export function sameWorkspace(a: string, b: string): boolean {
  return normalizeWorkspaceKey(a) === normalizeWorkspaceKey(b);
}

function has(list: string[], workspace: string): boolean {
  return list.some((entry) => sameWorkspace(entry, workspace));
}

function without(list: string[], workspace: string): string[] {
  return list.filter((entry) => !sameWorkspace(entry, workspace));
}

function paths(value: unknown): string[] {
  const result: string[] = [];
  for (const entry of Array.isArray(value) ? value : []) {
    if (typeof entry === 'string' && entry && !has(result, entry)) result.push(entry);
  }
  return result;
}

function withinLimit(workspaces: string[], pinned: string[]): string[] {
  let recent = 0;
  return workspaces.filter((entry) => {
    if (has(pinned, entry)) return true;
    recent += 1;
    return recent <= RECENT_PROJECT_LIMIT;
  });
}

/**
 * What a settings file holds, made safe to use: a pinned or last opened project is always listed. Nothing is cut
 * to the limit here, so a project never leaves the list just because the list was read.
 */
export function normalizeProjects(stored: StoredProjects): ProjectSettings {
  const pinnedWorkspaces = paths(stored.pinnedWorkspaces);
  const lastWorkspace = typeof stored.lastWorkspace === 'string' && stored.lastWorkspace ? stored.lastWorkspace : undefined;
  const workspaces = paths(stored.workspaces);
  if (lastWorkspace && !has(workspaces, lastWorkspace)) workspaces.unshift(lastWorkspace);
  for (const entry of pinnedWorkspaces) if (!has(workspaces, entry)) workspaces.push(entry);
  return { workspaces, pinnedWorkspaces, lastWorkspace };
}

/** The only step that drops projects: a new one pushes out the oldest beyond the limit. */
export function openProject(stored: StoredProjects, workspace: string): ProjectSettings {
  const { workspaces, pinnedWorkspaces } = normalizeProjects(stored);
  const reordered = [workspace, ...without(workspaces, workspace)];
  return {
    workspaces: has(workspaces, workspace) ? reordered : withinLimit(reordered, pinnedWorkspaces),
    pinnedWorkspaces,
    lastWorkspace: workspace,
  };
}

/** Unpinning drops nothing by itself: a project beyond the limit leaves when a new one is opened. */
export function pinProject(stored: StoredProjects, workspace: string, pinned: boolean): ProjectSettings {
  const { workspaces, pinnedWorkspaces, lastWorkspace } = normalizeProjects(stored);
  const others = without(pinnedWorkspaces, workspace);
  return {
    workspaces: has(workspaces, workspace) ? workspaces : [...workspaces, workspace],
    pinnedWorkspaces: pinned ? [workspace, ...others] : others,
    lastWorkspace,
  };
}

export function removeProject(stored: StoredProjects, workspace: string): ProjectSettings {
  const { workspaces, pinnedWorkspaces, lastWorkspace } = normalizeProjects(stored);
  return {
    workspaces: without(workspaces, workspace),
    pinnedWorkspaces: without(pinnedWorkspaces, workspace),
    lastWorkspace: lastWorkspace && sameWorkspace(lastWorkspace, workspace) ? undefined : lastWorkspace,
  };
}

/** Undoes a removal: the project goes back to where it was `before`, and later changes to the others stay. */
export function restoreProject(stored: StoredProjects, before: ProjectSettings, workspace: string): ProjectSettings {
  const { workspaces, pinnedWorkspaces, lastWorkspace } = normalizeProjects(stored);
  const putBack = (current: string[], previous: string[]): string[] => {
    const position = previous.findIndex((entry) => sameWorkspace(entry, workspace));
    if (position < 0 || has(current, workspace)) return current;
    const next = current.findIndex((entry) => has(previous.slice(position + 1), entry));
    const at = next < 0 ? current.length : next;
    return [...current.slice(0, at), previous[position], ...current.slice(at)];
  };
  return {
    workspaces: putBack(workspaces, before.workspaces),
    pinnedWorkspaces: putBack(pinnedWorkspaces, before.pinnedWorkspaces),
    lastWorkspace,
  };
}

/** Every listed project in sidebar order. Today's default project is always one of them. */
export function listProjects(stored: StoredProjects, defaultWorkspace: string): Array<{ path: string; pinned: boolean }> {
  const { workspaces, pinnedWorkspaces } = normalizeProjects(stored);
  const listed = has(workspaces, defaultWorkspace) ? workspaces : [...workspaces, defaultWorkspace];
  const pinned = pinnedWorkspaces.map((entry) => listed.find((candidate) => sameWorkspace(candidate, entry)) ?? entry);
  return [
    ...pinned.map((path) => ({ path, pinned: true })),
    ...listed.filter((path) => !has(pinned, path)).map((path) => ({ path, pinned: false })),
  ];
}

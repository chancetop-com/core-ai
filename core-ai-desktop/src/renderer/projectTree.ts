// Decides what the sidebar's project list shows, from the summaries the main process reads off disk.

export interface ArchivedRow {
  sessionId: string;
  title: string | null;
  archivedAt: number;
}

export interface ListedProject {
  path: string;
  /** Conversations outside the archive. */
  count: number;
  pinned?: boolean;
  archivedSessions?: ArchivedRow[];
}

/**
 * Projects in display order. An empty project is only worth a row while the user is in it or has it pinned.
 * Without an open project the user is in today's default one, whose folder is created with the first message.
 * One whose conversations are all archived is not empty.
 */
export function visibleProjects(projects: ListedProject[], active: string | null, defaultPath: string | null): string[] {
  const open = active ?? defaultPath;
  const shown = projects.filter((project) => project.pinned || project.count > 0 || Boolean(project.archivedSessions?.length)
    || project.path === open);
  const pinned = shown.filter((project) => project.pinned).map((project) => project.path);
  const others = shown.filter((project) => !project.pinned).map((project) => project.path);
  if (open && !pinned.includes(open) && !others.includes(open)) {
    if (active) others.unshift(open);
    // Past midnight the summaries still are of the day before.
    else others.push(open);
  }
  return [...pinned, ...others];
}

/** Archived conversations of every listed project, most recently archived first. */
export function archivedRows(projects: ListedProject[]): Array<ArchivedRow & { workspace: string }> {
  return projects
    .flatMap((project) => (project.archivedSessions ?? []).map((row) => ({ ...row, workspace: project.path })))
    .sort((a, b) => b.archivedAt - a.archivedAt);
}

/**
 * How many sessions to ask the engine for so that a page still fills up: it knows nothing about the
 * archive and lists archived sessions among the others.
 */
export function sessionPageLimit(pageSize: number, archived: number): number {
  return Math.min(pageSize + archived, 200);
}

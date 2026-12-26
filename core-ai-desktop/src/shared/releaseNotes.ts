// Release notes as the app shows them: the notes of the running version and its history come from
// CHANGELOG.md through the build, those of a version that is not installed yet from its GitHub release.

export interface ReleaseNotes {
  version: string;
  /** yyyy-mm-dd, when known. */
  date: string | null;
  /** Markdown. */
  notes: string;
}

const VERSION_PATTERN = /^\d+(?:\.\d+)*$/;
/** GitHub appends its generated pull request list to our text; releases before the changelog have nothing else. */
const GENERATED_NOTES = /^(?:<!-- Release notes generated|## What's Changed|## New Contributors|\*\*Full Changelog\*\*)/m;

export function compareVersions(left: string, right: string): number {
  const a = left.split('.').map(Number);
  const b = right.split('.').map(Number);
  for (let index = 0; index < Math.max(a.length, b.length); index += 1) {
    const diff = (a[index] ?? 0) - (b[index] ?? 0);
    if (diff !== 0) return Math.sign(diff);
  }
  return 0;
}

/** The part of a GitHub release body that was written for people. */
export function writtenNotes(body: unknown): string {
  if (typeof body !== 'string') return '';
  const text = body.replace(/\r\n/g, '\n');
  const generated = GENERATED_NOTES.exec(text);
  return (generated ? text.slice(0, generated.index) : text).trim();
}

/** Releases with notes that are newer than `after`, up to and including `upTo`; newest first. */
export function releasesBetween<T extends ReleaseNotes>(releases: readonly T[], after: string, upTo: string): T[] {
  return releases
    .filter((release) => release.notes && compareVersions(release.version, after) > 0 && compareVersions(release.version, upTo) <= 0)
    .sort((left, right) => compareVersions(right.version, left.version));
}

/**
 * What to announce after an update. An install that never recorded a seen version was updated from a
 * release without this feature: which one is unknown, so only the running version is announced.
 */
export function unseenReleases<T extends ReleaseNotes>(releases: readonly T[], seen: unknown, current: string): T[] {
  if (typeof seen === 'string' && VERSION_PATTERN.test(seen)) return releasesBetween(releases, seen, current);
  return releases.filter((release) => release.notes && release.version === current);
}
